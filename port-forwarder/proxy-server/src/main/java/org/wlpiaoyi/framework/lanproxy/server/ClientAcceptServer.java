package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessageType;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocol;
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

/**
 * 客户端接入端口。监听线程只负责 {@code accept}，握手、认证和读循环放到虚拟线程。
 * <p>
 * 同一 TLS 端口既接受控制连接，也接受数据连接。握手后的第一帧决定类型：
 * {@code AUTH} 走控制连接认证；{@code CONNECT} 走数据连接配对。
 * 控制连接顺序固定为：TLS 1.3 握手 → 校验 ALPN → 读取 {@code AUTH} → 校验 token 摘要 →
 * 登记在线 → 返回 {@code AUTH_OK} → 启动心跳。任一步失败都关闭这条新连接，不影响已经在线的会话。
 * 控制连接断开或读空闲后，只注销该 {@code clientId} 并关闭它自己的用户会话，不影响其他在线客户端。
 * </p>
 */
final class ClientAcceptServer implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ClientAcceptServer.class);

    private final ServerConfig config;
    private final ServerTls tls;
    private final ClientStore clients;
    private final ControlRegistry registry;
    private final MappingPortManager mappings;
    private final SessionQuota quota;
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    /** 握手超时后关闭对应 socket，避免单次读超时管不住整个握手过程。 */
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("lanproxy-tls-deadline-", 0).factory());
    private volatile SSLServerSocket listener;
    private volatile boolean closed;

    ClientAcceptServer(ServerConfig config, ServerTls tls, ClientStore clients,
                       ControlRegistry registry, MappingPortManager mappings, SessionQuota quota) {
        this.config = config;
        this.tls = tls;
        this.clients = clients;
        this.registry = registry;
        this.mappings = mappings;
        this.quota = quota;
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
                if (!quota.tryAcquire()) {
                    log.warn("[lanproxy-server] quota-exceeded kind=tls-accept peer={} used={} max={} rejected={}",
                            socket.getRemoteSocketAddress(), quota.used(), quota.max(), quota.rejected());
                    closeQuietly(socket);
                    continue;
                }
                try {
                    io.execute(() -> {
                        try {
                            handle(socket);
                        } finally {
                            quota.release();
                        }
                    });
                } catch (RuntimeException e) {
                    quota.release();
                    closeQuietly(socket);
                    throw e;
                }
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
     * 处理一条新接入。先完成 TLS，再按第一帧分流到控制连接或数据连接。
     */
    private void handle(SSLSocket socket) {
        String peer = String.valueOf(socket.getRemoteSocketAddress());
        try {
            try {
                handshake(socket);
                ServerTls.verifyNegotiatedSession(socket);
            } catch (IOException e) {
                log.warn("[lanproxy-server] tls-handshake-failed peer={} cause={}",
                        peer, e.getClass().getSimpleName());
                closeQuietly(socket);
                return;
            }
            log.info("[lanproxy-server] tls-handshake-ok peer={} protocol={} alpn={}",
                    peer, socket.getSession().getProtocol(), socket.getApplicationProtocol());
            socket.setSoTimeout(tls.handshakeTimeoutMillis());
            ProxyMessage first = ProxyFrameIO.read(socket.getInputStream());
            if (first == null) {
                closeQuietly(socket);
                return;
            }
            if (first.type() == ProxyMessageType.AUTH) {
                handleControl(socket, peer, first);
                return;
            }
            if (first.type() == ProxyMessageType.CONNECT) {
                handleData(socket, peer, first);
                return;
            }
            log.info("[lanproxy-server] accept-rejected peer={} reason=unexpected-first-frame type={}",
                    peer, first.type());
            closeQuietly(socket);
        } catch (SocketTimeoutException e) {
            log.warn("[lanproxy-server] handshake-or-auth-timeout peer={} cause={}",
                    peer, e.getClass().getSimpleName());
            closeQuietly(socket);
        } catch (ProxyProtocolException | IOException e) {
            log.info("[lanproxy-server] accept-closed peer={} cause={}", peer, e.getClass().getSimpleName());
            closeQuietly(socket);
        }
    }

    /**
     * 控制连接认证。成功后进入读循环；失败关闭本连接。
     */
    private void handleControl(SSLSocket socket, String peer, ProxyMessage auth) {
        ControlSession session = null;
        String clientId = auth.uri();
        try {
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
            if (!registry.tryRegister(clientId, session)) {
                log.info("[lanproxy-server] auth-rejected clientId={} peer={} reason=already-online", clientId, peer);
                session = null;
                return;
            }
            session.send(new ProxyMessage(ProxyMessageType.AUTH_OK, session.nextSerial(), clientId, new byte[0]));
            log.info("[lanproxy-server] client-online clientId={} peer={}", clientId, peer);
            socket.setSoTimeout(0);
            session.startKeepAlive(ProxyProtocol.SERVER_WRITE_IDLE_SECONDS, config.timeOut());
            readControlUntilClosed(session);
        } catch (SocketTimeoutException e) {
            log.warn("[lanproxy-server] handshake-or-auth-timeout peer={} cause={}",
                    peer, e.getClass().getSimpleName());
        } catch (ProxyProtocolException | IOException e) {
            log.info("[lanproxy-server] control-closed clientId={} peer={} cause={}",
                    safeClientId(clientId), peer, e.getClass().getSimpleName());
        } finally {
            if (session != null) {
                registry.unregister(clientId, session);
                mappings.closeClientSessions(clientId);
                session.close();
                log.info("[lanproxy-server] client-offline clientId={} peer={}", clientId, peer);
            } else {
                closeQuietly(socket);
            }
        }
    }

    /**
     * 认证成功后的控制连接读循环。处理客户端回报的会话失败 {@code DISCONNECT}。
     */
    private void readControlUntilClosed(ControlSession session) throws IOException {
        var in = session.socket().getInputStream();
        while (true) {
            ProxyMessage message = ProxyFrameIO.read(in);
            if (message == null) return;
            session.markRead();
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] control-frame clientId={} type={} payloadBytes={}",
                        session.clientId(), message.type(), message.payload().length);
            }
            if (message.type() == ProxyMessageType.HEARTBEAT) {
                session.send(ProxyMessage.heartbeat(session.nextSerial()));
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-server] heartbeat-replied clientId={} channel=control", session.clientId());
                }
                continue;
            }
            if (message.type() == ProxyMessageType.DISCONNECT) {
                UserSession userSession = mappings.find(message.uri());
                if (userSession != null && session.clientId().equals(userSession.clientId())) {
                    userSession.close("client-disconnect");
                    mappings.remove(userSession);
                }
                continue;
            }
            log.info("[lanproxy-server] control-ignored clientId={} type={}", session.clientId(), message.type());
        }
    }

    /**
     * 数据连接配对。URI 必须是 {@code sessionId@clientId}，载荷为同一 token。
     * 校验通过后进入数据读循环，直到会话结束。
     */
    private void handleData(SSLSocket socket, String peer, ProxyMessage connect) {
        UserSession session = null;
        try {
            String[] parts = connect.uri().split("@", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                log.info("[lanproxy-server] data-rejected peer={} reason=bad-uri", peer);
                return;
            }
            String sessionId = parts[0];
            String clientId = parts[1];
            String token = new String(connect.payload(), StandardCharsets.UTF_8);
            var record = clients.find(clientId);
            ControlSession control = registry.get(clientId);
            if (record.isEmpty() || control == null || !TokenDigest.matches(token, record.get().tokenHash())) {
                log.info("[lanproxy-server] data-rejected clientId={} sessionId={} peer={} reason=invalid-credentials",
                        safeClientId(clientId), sessionId, peer);
                return;
            }
            socket.setSoTimeout(0);
            session = mappings.pair(sessionId, clientId, socket);
            if (session == null) {
                log.info("[lanproxy-server] data-rejected clientId={} sessionId={} peer={} reason=unknown-session",
                        clientId, sessionId, peer);
                return;
            }
            readDataUntilClosed(socket, session);
        } catch (ProxyProtocolException | IOException e) {
            if (session != null) {
                session.close("data-closed");
            }
            log.info("[lanproxy-server] data-closed peer={} cause={}", peer, e.getClass().getSimpleName());
        } finally {
            if (session != null) {
                mappings.remove(session);
                session.close("data-ended");
            } else {
                closeQuietly(socket);
            }
        }
    }

    private void readDataUntilClosed(SSLSocket socket, UserSession session) throws IOException {
        var in = socket.getInputStream();
        while (!session.isClosed()) {
            ProxyMessage message = ProxyFrameIO.read(in);
            if (message == null) return;
            session.markDataRead();
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] data-frame sessionId={} type={} payloadBytes={}",
                        session.sessionId(), message.type(), message.payload().length);
            }
            if (message.type() == ProxyMessageType.HEARTBEAT) {
                session.replyHeartbeat();
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-server] heartbeat-replied sessionId={} channel=data", session.sessionId());
                }
                continue;
            }
            if (message.type() == ProxyMessageType.TRANSFER) {
                if (!session.sessionId().equals(message.uri())) {
                    throw new IOException("TRANSFER sessionId mismatch");
                }
                session.writeToUser(message.payload());
                continue;
            }
            if (message.type() == ProxyMessageType.DISCONNECT) {
                session.close("client-disconnect");
                return;
            }
            throw new IOException("Unexpected data frame: " + message.type());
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
