package org.wlpiaoyi.framework.lanproxy.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.ConnectTarget;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessageType;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocolException;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端控制连接。先完成 TLS，再发送 {@code AUTH}，收到 {@code AUTH_OK} 后保持读循环。
 * 收到 {@code CONNECT} 后按帧内目标连接内网，不查本地映射表。阶段 3 认证失败直接结束，不做自动重连。
 * 日志不输出 token。
 */
final class ControlClient implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ControlClient.class);

    private final ClientConfig config;
    private final ClientTls tls;
    private final AtomicLong serial = new AtomicLong();
    private final Object writeLock = new Object();
    private final ConcurrentHashMap<String, DataSession> sessions = new ConcurrentHashMap<>();
    private volatile SSLSocket socket;

    ControlClient(ClientConfig config, ClientTls tls) {
        this.config = config;
        this.tls = tls;
    }

    /**
     * 建立控制连接并完成认证。
     *
     * @throws IOException TLS 失败，或服务器未返回 {@code AUTH_OK}
     */
    void connectAndAuthenticate() throws IOException {
        SSLSocket connected;
        try {
            connected = tls.connect(config.serverHost(), config.serverPort());
        } catch (IOException e) {
            log.warn("[lanproxy-client] tls-handshake-failed server={}:{} cause={}",
                    config.serverHost(), config.serverPort(), e.getClass().getSimpleName());
            throw e;
        }
        this.socket = connected;
        log.info("[lanproxy-client] tls-handshake-ok server={}:{} protocol={} alpn={}",
                config.serverHost(), config.serverPort(),
                connected.getSession().getProtocol(), connected.getApplicationProtocol());
        send(new ProxyMessage(
                ProxyMessageType.AUTH,
                serial.incrementAndGet(),
                config.clientId(),
                config.token().getBytes(StandardCharsets.UTF_8)));
        log.info("[lanproxy-client] auth-sent clientId={} server={}:{}",
                config.clientId(), config.serverHost(), config.serverPort());
        connected.setSoTimeout(config.tls().handshakeTimeoutMillis());
        ProxyMessage response = ProxyFrameIO.read(connected.getInputStream());
        connected.setSoTimeout(0);
        if (response == null || response.type() != ProxyMessageType.AUTH_OK) {
            log.info("[lanproxy-client] auth-rejected clientId={} server={}:{} reason=no-auth-ok",
                    config.clientId(), config.serverHost(), config.serverPort());
            throw new IOException("Authentication rejected by server");
        }
        log.info("[lanproxy-client] auth-ok clientId={} server={}:{}",
                config.clientId(), config.serverHost(), config.serverPort());
    }

    /**
     * 认证成功后阻塞读取控制帧，直到对端关闭。
     *
     * @throws IOException 读失败或连接被关闭
     */
    void readUntilClosed() throws IOException {
        SSLSocket connected = socket;
        if (connected == null) throw new IOException("Control connection is not established");
        var in = connected.getInputStream();
        while (true) {
            ProxyMessage message = ProxyFrameIO.read(in);
            if (message == null) {
                log.info("[lanproxy-client] control-closed clientId={}", config.clientId());
                return;
            }
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-client] control-frame clientId={} type={} payloadBytes={}",
                        config.clientId(), message.type(), message.payload().length);
            }
            if (message.type() == ProxyMessageType.HEARTBEAT) {
                continue;
            }
            if (message.type() == ProxyMessageType.CONNECT) {
                String sessionId = message.uri();
                byte[] payload = message.payload();
                Thread.startVirtualThread(() -> openSession(sessionId, payload));
                continue;
            }
            if (message.type() == ProxyMessageType.DISCONNECT) {
                DataSession session = sessions.remove(message.uri());
                if (session != null) session.close("server-disconnect");
                continue;
            }
            log.info("[lanproxy-client] control-ignored clientId={} type={}",
                    config.clientId(), message.type());
        }
    }

    /**
     * 按服务器下发的目标建立会话。失败时通过控制连接回 {@code DISCONNECT}，客户端进程继续运行。
     */
    private void openSession(String sessionId, byte[] payload) {
        DataSession session = null;
        try {
            ConnectTarget target = ConnectTarget.decode(payload);
            log.info("[lanproxy-client] connect-received sessionId={} lanHost={} lanPort={}",
                    sessionId, target.lanHost(), target.lanPort());
            session = new DataSession(sessionId, config, tls, target.lanHost(), target.lanPort());
            sessions.put(sessionId, session);
            session.open();
            session.startLanPump();
            session.readDataUntilClosed();
        } catch (ProxyProtocolException | IOException e) {
            log.info("[lanproxy-client] session-failed sessionId={} cause={} message={}",
                    sessionId, e.getClass().getSimpleName(), e.getMessage());
            try {
                send(new ProxyMessage(ProxyMessageType.DISCONNECT, serial.incrementAndGet(), sessionId, new byte[0]));
            } catch (IOException ignored) {
            }
        } finally {
            if (session != null) {
                sessions.remove(sessionId, session);
                session.close("session-ended");
            }
        }
    }

    private void send(ProxyMessage message) throws IOException {
        SSLSocket connected = socket;
        if (connected == null) throw new IOException("Control connection is not established");
        synchronized (writeLock) {
            ProxyFrameIO.write(connected.getOutputStream(), message);
        }
    }

    /** 关闭控制连接和全部用户会话。进程退出钩子和失败路径都可以调用。 */
    @Override
    public void close() {
        for (DataSession session : sessions.values()) {
            session.close("client-stop");
        }
        sessions.clear();
        SSLSocket connected = socket;
        if (connected == null) return;
        try {
            connected.close();
        } catch (IOException ignored) {
        }
    }
}
