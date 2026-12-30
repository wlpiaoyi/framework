package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.IdleKeepAlive;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一条已通过 token 校验的控制连接。
 * 读循环在接入线程，{@code CONNECT}/{@code DISCONNECT}/{@code HEARTBEAT} 可能由映射端口线程或空闲检测写入，因此写出要加锁。
 * {@link #close()} 可被读循环结束、读空闲和进程退出并发调用，只会真正关闭一次 socket。
 */
final class ControlSession {
    private static final Logger log = LoggerFactory.getLogger(ControlSession.class);

    private final String clientId;
    private final SSLSocket socket;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong serial = new AtomicLong();
    private final Object writeLock = new Object();
    private volatile IdleKeepAlive keepAlive;

    ControlSession(String clientId, SSLSocket socket) {
        this.clientId = clientId;
        this.socket = socket;
    }

    String clientId() {
        return clientId;
    }

    SSLSocket socket() {
        return socket;
    }

    long nextSerial() {
        return serial.incrementAndGet();
    }

    /**
     * 认证成功后启动心跳。写空闲发送 {@code HEARTBEAT}；读空闲关闭控制连接，随后由接入线程清理该客户端会话。
     */
    void startKeepAlive(int writeIdleSeconds, int readIdleSeconds) {
        IdleKeepAlive started = IdleKeepAlive.tunnel(
                writeIdleSeconds,
                readIdleSeconds,
                this::sendHeartbeat,
                () -> {
                    log.info("[lanproxy-server] control-idle clientId={} reason=read-idle", clientId);
                    close();
                });
        this.keepAlive = started;
        if (closed.get()) {
            started.close();
            return;
        }
        started.start();
    }

    /** 控制连接读到完整帧后刷新读空闲计时。 */
    void markRead() {
        IdleKeepAlive current = keepAlive;
        if (current != null) current.markRead();
    }

    /**
     * 向控制连接写出一帧。多线程同时下发建连、断开或心跳时按调用顺序整帧写出。
     *
     * @throws IOException 控制连接已关闭或写入失败
     */
    void send(ProxyMessage message) throws IOException {
        synchronized (writeLock) {
            if (closed.get()) throw new IOException("Control connection is closed");
            ProxyFrameIO.write(socket.getOutputStream(), message);
            IdleKeepAlive current = keepAlive;
            if (current != null) current.markWrite();
        }
    }

    /** 控制连接写空闲时发送心跳。 */
    private void sendHeartbeat() {
        try {
            send(ProxyMessage.heartbeat(nextSerial()));
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] heartbeat-sent clientId={} channel=control", clientId);
            }
        } catch (IOException e) {
            close();
        }
    }

    /** 关闭控制连接。重复调用是安全的。 */
    void close() {
        if (!closed.compareAndSet(false, true)) return;
        IdleKeepAlive current = keepAlive;
        if (current != null) current.close();
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
