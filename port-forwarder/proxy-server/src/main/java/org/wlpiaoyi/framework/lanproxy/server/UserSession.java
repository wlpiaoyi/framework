package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * 关闭可被用户读循环、数据读循环和控制连接断开并发触发，只会执行一次。
 */
final class UserSession {
    private static final Logger log = LoggerFactory.getLogger(UserSession.class);

    private final String sessionId;
    private final String clientId;
    private final int inetPort;
    private final Socket userSocket;
    private final CountDownLatch paired = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong serial = new AtomicLong();
    private final Object dataWriteLock = new Object();
    private volatile SSLSocket dataSocket;

    UserSession(String sessionId, String clientId, int inetPort, Socket userSocket) {
        this.sessionId = sessionId;
        this.clientId = clientId;
        this.inetPort = inetPort;
        this.userSocket = userSocket;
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
     */
    void writeToUser(byte[] payload) throws IOException {
        if (closed.get()) return;
        OutputStream out = userSocket.getOutputStream();
        out.write(payload);
        out.flush();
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
        }
    }

    /**
     * 结束本会话：先尽量通知对端，再关闭用户连接和数据连接。
     * 控制连接不在这里关闭。
     */
    void close(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        paired.countDown();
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
        try {
            userSocket.close();
        } catch (IOException ignored) {
        }
        log.info("[lanproxy-server] session-closed sessionId={} clientId={} inetPort={} reason={}",
                sessionId, clientId, inetPort, reason);
    }

    boolean isClosed() {
        return closed.get();
    }
}
