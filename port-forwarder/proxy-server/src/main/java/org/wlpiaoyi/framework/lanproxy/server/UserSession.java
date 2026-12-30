package org.wlpiaoyi.framework.lanproxy.server;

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
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一条外部用户会话：用户连接、数据连接，以及等待客户端回报配对。
 * 配对完成前不读取用户连接，避免 HTTP 请求在数据通道就绪前被吃掉。
 * 同一映射端口上的多条会话各自持有独立 {@code sessionId}、数据连接和读写循环，互不共用缓冲。
 * 关闭可被用户读循环、数据读循环、空闲检测和控制连接断开并发触发，只会执行一次。
 */
final class UserSession {
    private static final Logger log = LoggerFactory.getLogger(UserSession.class);

    private final String sessionId;
    private final String clientId;
    private final int inetPort;
    private final Socket userSocket;
    private final PortMetrics metrics;
    private final CountDownLatch paired = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong serial = new AtomicLong();
    private final Object dataWriteLock = new Object();
    private final Object userWriteLock = new Object();
    private volatile SSLSocket dataSocket;
    private volatile IdleKeepAlive userIdle;
    private volatile IdleKeepAlive dataKeepAlive;

    UserSession(String sessionId, String clientId, int inetPort, Socket userSocket, PortMetrics metrics) {
        this.sessionId = sessionId;
        this.clientId = clientId;
        this.inetPort = inetPort;
        this.userSocket = userSocket;
        this.metrics = metrics;
    }

    String sessionId() {
        return sessionId;
    }

    String clientId() {
        return clientId;
    }

    int inetPort() {
        return inetPort;
    }

    /**
     * 数据连接校验通过后绑定，并唤醒等待配对的映射处理线程。
     *
     * @return 会话仍打开且尚未配对时返回 {@code true}
     */
    boolean attachData(SSLSocket socket) {
        if (closed.get() || dataSocket != null) return false;
        this.dataSocket = socket;
        paired.countDown();
        return true;
    }

    /**
     * 等待客户端数据连接配对。
     *
     * @return 时限内配对成功返回 {@code true}
     */
    boolean awaitPaired() throws InterruptedException {
        return paired.await(ProxyProtocol.PAIR_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS) && dataSocket != null && !closed.get();
    }

    /**
     * 配对完成后启动用户连接空闲检测和数据连接心跳。
     * 用户连接 1200 秒无读写关闭；数据连接按服务器写空闲发心跳、读空闲断开。
     */
    void startKeepAlive(int serverWriteIdleSeconds, int readIdleSeconds) {
        if (closed.get()) return;
        IdleKeepAlive user = IdleKeepAlive.user(ProxyProtocol.USER_IDLE_SECONDS, () -> {
            log.info("[lanproxy-server] session-idle sessionId={} clientId={} inetPort={} reason=user-idle",
                    sessionId, clientId, inetPort);
            close("user-idle");
        });
        IdleKeepAlive data = IdleKeepAlive.tunnel(
                serverWriteIdleSeconds,
                readIdleSeconds,
                this::sendHeartbeat,
                () -> {
                    log.info("[lanproxy-server] session-idle sessionId={} clientId={} inetPort={} reason=data-read-idle",
                            sessionId, clientId, inetPort);
                    close("data-read-idle");
                });
        this.userIdle = user;
        this.dataKeepAlive = data;
        if (closed.get()) {
            user.close();
            data.close();
            return;
        }
        user.start();
        data.start();
    }

    /** 收到对端心跳后回以心跳。 */
    void replyHeartbeat() throws IOException {
        sendData(ProxyMessage.heartbeat(serial.incrementAndGet()));
    }

    /** 数据连接读到完整帧后刷新读空闲计时。 */
    void markDataRead() {
        IdleKeepAlive keepAlive = dataKeepAlive;
        if (keepAlive != null) keepAlive.markRead();
    }

    /**
     * 配对完成后把用户字节封成 {@code TRANSFER} 写到数据连接，直到用户端结束。
     */
    void pumpUserToData() {
        SSLSocket data = dataSocket;
        if (data == null) return;
        byte[] buffer = new byte[ProxyProtocol.READ_BUFFER_SIZE];
        try {
            var in = userSocket.getInputStream();
            while (!closed.get()) {
                int read = in.read(buffer);
                if (read < 0) break;
                if (read == 0) continue;
                markUserRead();
                metrics.addRead(inetPort, clientId, read);
                // 第 6.1 节：一次读通常一帧；超过单帧载荷上限时拆成多帧 TRANSFER，uri=sessionId。
                for (byte[] payload : TransferFrames.split(buffer, 0, read, sessionId)) {
                    sendData(new ProxyMessage(ProxyMessageType.TRANSFER, serial.incrementAndGet(), sessionId, payload));
                }
                if (log.isDebugEnabled()) {
                    log.debug("[lanproxy-server] transfer sessionId={} direction=user-to-data bytes={}", sessionId, read);
                }
            }
        } catch (IOException e) {
            if (!closed.get() && log.isDebugEnabled()) {
                log.debug("[lanproxy-server] user-read-ended sessionId={} cause={}", sessionId, e.getClass().getSimpleName());
            }
        } finally {
            close("user-ended");
        }
    }

    /**
     * 把数据连接上的 {@code TRANSFER} 载荷写回用户连接。调用方已确认帧属于本会话。
     * 关闭开始后，已经读出的载荷仍会写完并 flush，再关 socket。
     */
    void writeToUser(byte[] payload) throws IOException {
        synchronized (userWriteLock) {
            if (userSocket.isClosed()) return;
            OutputStream out = userSocket.getOutputStream();
            out.write(payload);
            out.flush();
            markUserWrite();
            metrics.addWrite(inetPort, clientId, payload.length);
        }
        if (log.isDebugEnabled()) {
            log.debug("[lanproxy-server] transfer sessionId={} direction=data-to-user bytes={}",
                    sessionId, payload.length);
        }
    }

    void sendData(ProxyMessage message) throws IOException {
        SSLSocket data = dataSocket;
        if (data == null) throw new IOException("Data connection is not paired");
        synchronized (dataWriteLock) {
            ProxyFrameIO.write(data.getOutputStream(), message);
            IdleKeepAlive keepAlive = dataKeepAlive;
            if (keepAlive != null) keepAlive.markWrite();
        }
    }

    /** 数据连接写空闲时发送心跳。失败则结束本会话。 */
    private void sendHeartbeat() {
        try {
            sendData(ProxyMessage.heartbeat(serial.incrementAndGet()));
            if (log.isDebugEnabled()) {
                log.debug("[lanproxy-server] heartbeat-sent sessionId={} channel=data", sessionId);
            }
        } catch (IOException e) {
            close("data-heartbeat-failed");
        }
    }

    private void markUserRead() {
        IdleKeepAlive keepAlive = userIdle;
        if (keepAlive != null) keepAlive.markRead();
    }

    private void markUserWrite() {
        IdleKeepAlive keepAlive = userIdle;
        if (keepAlive != null) keepAlive.markWrite();
    }

    /**
     * 结束本会话：停止空闲检测，尽量把已写出的用户字节刷出，再通知对端并关闭连接。
     * 控制连接不在这里关闭。
     */
    void close(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        paired.countDown();
        stopKeepAlive(userIdle);
        stopKeepAlive(dataKeepAlive);
        SSLSocket data = dataSocket;
        if (data != null) {
            try {
                sendData(new ProxyMessage(ProxyMessageType.DISCONNECT, serial.incrementAndGet(), sessionId, new byte[0]));
            } catch (IOException ignored) {
            }
            try {
                data.close();
            } catch (IOException ignored) {
            }
        }
        synchronized (userWriteLock) {
            try {
                if (!userSocket.isClosed()) {
                    userSocket.getOutputStream().flush();
                }
            } catch (IOException ignored) {
            }
            try {
                userSocket.close();
            } catch (IOException ignored) {
            }
        }
        log.info("[lanproxy-server] session-closed sessionId={} clientId={} inetPort={} reason={}",
                sessionId, clientId, inetPort, reason);
    }

    boolean isClosed() {
        return closed.get();
    }

    private static void stopKeepAlive(IdleKeepAlive keepAlive) {
        if (keepAlive != null) keepAlive.close();
    }
}
