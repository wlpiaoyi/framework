package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessageType;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocolException;
import org.wlpiaoyi.framework.lanproxy.protocol.TokenDigest;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端接入端口。监听线程只负责 {@code accept}，握手、认证和读循环放到虚拟线程。
 * <p>
 * 处理顺序固定为：TLS 1.3 握手 → 校验 ALPN → 读取 {@code AUTH} → 校验 token 摘要 →
 * 登记在线 → 返回 {@code AUTH_OK}。任一步失败都关闭这条新连接，不影响已经在线的会话。
 * </p>
 */
final class ClientAcceptServer implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ClientAcceptServer.class);

    private final ServerConfig config;
    private final ServerTls tls;
    private final ClientStore clients;
    private final ControlRegistry registry;
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    /** 握手超时后关闭对应 socket，避免单次读超时管不住整个握手过程。 */
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("lanproxy-tls-deadline-", 0).factory());
    private final AtomicLong serial = new AtomicLong();
    private volatile SSLServerSocket listener;
    private volatile boolean closed;

    ClientAcceptServer(ServerConfig config, ServerTls tls, ClientStore clients, ControlRegistry registry) {
        this.config = config;
        this.tls = tls;
        this.clients = clients;
        this.registry = registry;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    /**
     * 绑定 TLS 端口并启动非守护平台线程执行 accept 循环。
     *
     * @throws IOException 端口绑定失败
     */
    void start() throws IOException {
        listener = tls.bind(config.bindAddress(), config.port());
        Thread.ofPlatform().name("lanproxy-accept").start(this::acceptLoop);
        log.info("[lanproxy-server] tls-listen address={}:{} protocol=TLSv1.3 alpn=lanproxy/1",
                config.bindAddress(), config.port());
    }

    private void acceptLoop() {
        SSLServerSocket serverSocket = listener;
        try {
            while (!closed && serverSocket != null && !serverSocket.isClosed()) {
                SSLSocket socket = (SSLSocket) serverSocket.accept();
                io.execute(() -> handle(socket));
            }
        } catch (IOException e) {
            if (!closed) {
                log.error("[lanproxy-server] accept-failed cause={}", e.getClass().getSimpleName(), e);
            }
        } finally {
            log.info("[lanproxy-server] tls-listen-stopped address={}:{}", config.bindAddress(), config.port());
        }
    }

    /**
     * 处理一条新接入。认证失败或重复上线时关闭本连接；认证成功后阻塞读到对端结束。
     */
    private void handle(SSLSocket socket) {
        String peer = String.valueOf(socket.getRemoteSocketAddress());
        ControlSession session = null;
        String clientId = null;
        try {
            try {
                handshake(socket);
                ServerTls.verifyNegotiatedSession(socket);
            } catch (IOException e) {
                log.warn("[lanproxy-server] tls-handshake-failed peer={} cause={}",
                        peer, e.getClass().getSimpleName());
                return;
            }
            log.info("[lanproxy-server] tls-handshake-ok peer={} protocol={} alpn={}",
                    peer, socket.getSession().getProtocol(), socket.getApplicationProtocol());
            // 握手完成后才读应用帧；认证阶段沿用较短超时，避免未认证连接一直占着。
            socket.setSoTimeout(tls.handshakeTimeoutMillis());
            ProxyMessage auth = ProxyFrameIO.read(socket.getInputStream());
            if (auth == null || auth.type() != ProxyMessageType.AUTH) {
                log.info("[lanproxy-server] auth-rejected peer={} reason=missing-auth", peer);
                return;
            }
            clientId = auth.uri();
            String token = new String(auth.payload(), StandardCharsets.UTF_8);
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] auth-frame clientId={} peer={} payloadBytes={}",
                        safeClientId(clientId), peer, auth.payload().length);
            }
            var record = clients.find(clientId);
            if (record.isEmpty() || !TokenDigest.matches(token, record.get().tokenHash())) {
                log.info("[lanproxy-server] auth-rejected clientId={} peer={} reason=invalid-credentials",
                        safeClientId(clientId), peer);
                return;
            }
            session = new ControlSession(clientId, socket);
            // 重复上线拒绝新连接，已登记的控制连接继续服务。
            if (!registry.tryRegister(clientId, session)) {
                log.info("[lanproxy-server] auth-rejected clientId={} peer={} reason=already-online", clientId, peer);
                session = null;
                return;
            }
            ProxyFrameIO.write(socket.getOutputStream(),
                    new ProxyMessage(ProxyMessageType.AUTH_OK, serial.incrementAndGet(), clientId, new byte[0]));
            log.info("[lanproxy-server] client-online clientId={} peer={}", clientId, peer);
            socket.setSoTimeout(0);
            readUntilClosed(socket, clientId);
        } catch (SocketTimeoutException e) {
            log.warn("[lanproxy-server] handshake-or-auth-timeout peer={} cause={}",
                    peer, e.getClass().getSimpleName());
        } catch (ProxyProtocolException | IOException e) {
            log.info("[lanproxy-server] control-closed clientId={} peer={} cause={}",
                    safeClientId(clientId), peer, e.getClass().getSimpleName());
        } finally {
            if (session != null) {
                registry.unregister(clientId, session);
                session.close();
                log.info("[lanproxy-server] client-offline clientId={} peer={}", clientId, peer);
            } else {
                closeQuietly(socket);
            }
        }
    }

    /**
     * 认证成功后的控制连接读循环。阶段 2 只保持连接，心跳以外的帧记 DEBUG 后忽略。
     */
    private void readUntilClosed(SSLSocket socket, String clientId) throws IOException {
        var in = socket.getInputStream();
        while (true) {
            ProxyMessage message = ProxyFrameIO.read(in);
            if (message == null) return;
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] control-frame clientId={} type={} payloadBytes={}",
                        clientId, message.type(), message.payload().length);
            }
            if (message.type() == ProxyMessageType.HEARTBEAT) {
                continue;
            }
            log.info("[lanproxy-server] control-ignored clientId={} type={}", clientId, message.type());
        }
    }

    /**
     * 带整体时限的握手。超时任务关闭 socket，让阻塞中的握手退出。
     */
    private void handshake(SSLSocket socket) throws IOException {
        socket.setSoTimeout(tls.handshakeTimeoutMillis());
        AtomicBoolean finished = new AtomicBoolean();
        var deadline = deadlines.schedule(() -> {
            if (finished.compareAndSet(false, true)) {
                Thread.startVirtualThread(() -> closeQuietly(socket));
            }
        }, tls.handshakeTimeoutMillis(), TimeUnit.MILLISECONDS);
        try {
            socket.startHandshake();
        } catch (IOException e) {
            if (!finished.compareAndSet(false, true)) {
                throw new SocketTimeoutException("TLS handshake timed out");
            }
            throw e;
        } finally {
            deadline.cancel(false);
        }
        if (!finished.compareAndSet(false, true)) {
            throw new SocketTimeoutException("TLS handshake timed out");
        }
    }

    private static String safeClientId(String clientId) {
        return clientId == null || clientId.isBlank() ? "-" : clientId;
    }

    private static void closeQuietly(SSLSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    /** 停止监听并打断接入任务。已在线会话随各自 socket 关闭而结束。 */
    @Override
    public void close() {
        closed = true;
        SSLServerSocket serverSocket = listener;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        io.shutdownNow();
        deadlines.shutdownNow();
    }
}
