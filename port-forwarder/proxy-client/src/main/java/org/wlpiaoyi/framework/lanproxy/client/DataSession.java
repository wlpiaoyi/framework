package org.wlpiaoyi.framework.lanproxy.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.IdleKeepAlive;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessageType;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocol;
import org.wlpiaoyi.framework.lanproxy.protocol.TransferFrames;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端一条用户会话：内网连接加一条到服务器的数据连接。
 * 每条会话独立 {@code sessionId}、数据连接和内网连接，同一客户端可同时维持多条。
 * 内网读循环把字节封成 {@code TRANSFER}；数据读循环把 {@code TRANSFER} 写回内网。
 * 关闭只会执行一次，并同时关掉这两条连接。
 */
final class DataSession {
    private static final Logger log = LoggerFactory.getLogger(DataSession.class);

    private final String sessionId;
    private final ClientConfig config;
    private final ClientTls tls;
    private final OutboundQuota quota;
    private final String lanHost;
    private final int lanPort;
    private boolean lanQuotaHeld;
    private boolean dataQuotaHeld;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong serial = new AtomicLong();
    private final Object dataWriteLock = new Object();
    private final Object lanWriteLock = new Object();
    private volatile Socket lanSocket;
    private volatile SSLSocket dataSocket;
    private volatile IdleKeepAlive keepAlive;

    DataSession(String sessionId, ClientConfig config, ClientTls tls, OutboundQuota quota, String lanHost, int lanPort) {
        this.sessionId = sessionId;
        this.config = config;
        this.tls = tls;
        this.quota = quota;
        this.lanHost = lanHost;
        this.lanPort = lanPort;
    }

    String sessionId() {
        return sessionId;
    }

    /**
     * 先连内网，再建立数据连接并发送带 token 的 {@code CONNECT}。
     *
     * @throws IOException 内网不可达，或数据连接/认证失败
     */
    synchronized void open() throws IOException {
        if (!quota.tryAcquire()) {
            log.warn("[lanproxy-client] quota-exceeded kind=lan sessionId={} max={} rejected={}",
                    sessionId, quota.max(), quota.rejected());
            throw new IOException("Outbound quota exceeded");
        }
        lanQuotaHeld = true;
        Socket lan = new Socket();
        lan.connect(new InetSocketAddress(lanHost, lanPort), config.tls().connectTimeoutMillis());
        this.lanSocket = lan;
        log.info("[lanproxy-client] lan-connect-ok sessionId={} lanHost={} lanPort={}", sessionId, lanHost, lanPort);
        if (!quota.tryAcquire()) {
            log.warn("[lanproxy-client] quota-exceeded kind=data sessionId={} max={} rejected={}",
                    sessionId, quota.max(), quota.rejected());
            throw new IOException("Outbound quota exceeded");
        }
        dataQuotaHeld = true;
        SSLSocket data = tls.connect(config.serverHost(), config.serverPort());
        this.dataSocket = data;
        send(new ProxyMessage(
                ProxyMessageType.CONNECT,
                serial.incrementAndGet(),
                sessionId + "@" + config.clientId(),
                config.token().getBytes(StandardCharsets.UTF_8)));
        log.info("[lanproxy-client] data-connect-ok sessionId={} clientId={}", sessionId, config.clientId());
        startKeepAlive();
    }

    /** 启动内网到数据连接的读循环。数据连接读循环由调用方在当前线程执行。 */
    void startLanPump() {
        Thread.startVirtualThread(this::pumpLanToData);
    }

    void readDataUntilClosed() throws IOException {
        SSLSocket data = dataSocket;
        if (data == null) throw new IOException("Data connection is not established");
        var in = data.getInputStream();
        try {
            readDataLoop(in);
        } catch (IOException e) {
            // 内网读循环结束时会关掉数据连接，这里视为正常收尾。
            if (closed.get()) return;
            throw e;
        }
    }

    private void startKeepAlive() {
        IdleKeepAlive started = IdleKeepAlive.tunnel(
                ProxyProtocol.CLIENT_WRITE_IDLE_SECONDS,
                ProxyProtocol.READ_IDLE_SECONDS,
                this::sendHeartbeat,
                () -> {
                    log.info("[lanproxy-client] session-idle sessionId={} reason=data-read-idle", sessionId);
                    close("data-read-idle");
                });
        this.keepAlive = started;
        if (closed.get()) {
            started.close();
            return;
        }
        started.start();
    }

    private void readDataLoop(InputStream in) throws IOException {
        while (!closed.get()) {
            ProxyMessage message = ProxyFrameIO.read(in);
            if (message == null) return;
            markRead();
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-client] data-frame sessionId={} type={} payloadBytes={}",
                        sessionId, message.type(), message.payload().length);
            }
            if (message.type() == ProxyMessageType.HEARTBEAT) {
                send(ProxyMessage.heartbeat(serial.incrementAndGet()));
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-client] heartbeat-replied sessionId={} channel=data", sessionId);
                }
                continue;
            }
            if (message.type() == ProxyMessageType.TRANSFER) {
                if (!sessionId.equals(message.uri())) {
                    throw new IOException("TRANSFER sessionId mismatch");
                }
                Socket lan = lanSocket;
                if (lan == null) return;
                byte[] payload = message.payload();
                synchronized (lanWriteLock) {
                    if (lan.isClosed()) return;
                    var out = lan.getOutputStream();
                    out.write(payload);
                    out.flush();
                }
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-client] transfer sessionId={} direction=data-to-lan bytes={}",
                            sessionId, payload.length);
                }
                continue;
            }
            if (message.type() == ProxyMessageType.DISCONNECT) {
                return;
            }
            throw new IOException("Unexpected data frame: " + message.type());
        }
    }

    private void pumpLanToData() {
        Socket lan = lanSocket;
        if (lan == null) return;
        byte[] buffer = new byte[ProxyProtocol.READ_BUFFER_SIZE];
        try {
            var in = lan.getInputStream();
            while (!closed.get()) {
                int read = in.read(buffer);
                if (read < 0) break;
                if (read == 0) continue;
                // 第 6.1 节：一次读通常一帧；超过单帧载荷上限时拆成多帧 TRANSFER，uri=sessionId。
                for (byte[] payload : TransferFrames.split(buffer, 0, read, sessionId)) {
                    send(new ProxyMessage(ProxyMessageType.TRANSFER, serial.incrementAndGet(), sessionId, payload));
                }
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-client] transfer sessionId={} direction=lan-to-data bytes={}", sessionId, read);
                }
            }
        } catch (IOException e) {
            if (!closed.get() && log.isDebugEnabled()) {
                log.debug("[lanproxy-client] lan-read-ended sessionId={} cause={}", sessionId, e.getClass().getSimpleName());
            }
        } finally {
            close("lan-ended");
        }
    }

    private void send(ProxyMessage message) throws IOException {
        SSLSocket data = dataSocket;
        if (data == null) throw new IOException("Data connection is not established");
        synchronized (dataWriteLock) {
            ProxyFrameIO.write(data.getOutputStream(), message);
            IdleKeepAlive current = keepAlive;
            if (current != null) current.markWrite();
        }
    }

    private void sendHeartbeat() {
        try {
            send(ProxyMessage.heartbeat(serial.incrementAndGet()));
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-client] heartbeat-sent sessionId={} channel=data", sessionId);
            }
        } catch (IOException e) {
            close("data-heartbeat-failed");
        }
    }

    private void markRead() {
        IdleKeepAlive current = keepAlive;
        if (current != null) current.markRead();
    }

    /**
     * 关闭内网连接和数据连接。先刷出尚未写完的内网字节，再通知对端。
     * 重复调用是安全的。
     */
    synchronized void close(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        IdleKeepAlive current = keepAlive;
        if (current != null) current.close();
        SSLSocket data = dataSocket;
        if (data != null) {
            try {
                send(new ProxyMessage(ProxyMessageType.DISCONNECT, serial.incrementAndGet(), sessionId, new byte[0]));
            } catch (IOException ignored) {
            }
            try {
                data.close();
            } catch (IOException ignored) {
            }
        }
        Socket lan = lanSocket;
        if (lan != null) {
            synchronized (lanWriteLock) {
                try {
                    if (!lan.isClosed()) {
                        lan.getOutputStream().flush();
                    }
                } catch (IOException ignored) {
                }
                try {
                    lan.close();
                } catch (IOException ignored) {
                }
            }
        }
        if (lanQuotaHeld) {
            lanQuotaHeld = false;
            quota.release();
        }
        if (dataQuotaHeld) {
            dataQuotaHeld = false;
            quota.release();
        }
        log.info("[lanproxy-client] session-closed sessionId={} reason={}", sessionId, reason);
    }
}
