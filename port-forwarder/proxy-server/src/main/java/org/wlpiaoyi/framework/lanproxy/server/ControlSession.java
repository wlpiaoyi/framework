package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.lanproxy.protocol.ProxyFrameIO;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一条已通过 token 校验的控制连接。
 * 读循环在接入线程，{@code CONNECT}/{@code DISCONNECT} 可能由映射端口线程写入，因此写出要加锁。
 * {@link #close()} 可被读循环结束和进程退出并发调用，只会真正关闭一次 socket。
 */
final class ControlSession {
    private final String clientId;
    private final SSLSocket socket;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong serial = new AtomicLong();
    private final Object writeLock = new Object();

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
     * 向控制连接写出一帧。多线程同时下发建连或断开时按调用顺序整帧写出。
     *
     * @throws IOException 控制连接已关闭或写入失败
     */
    void send(ProxyMessage message) throws IOException {
        synchronized (writeLock) {
            if (closed.get()) throw new IOException("Control connection is closed");
            ProxyFrameIO.write(socket.getOutputStream(), message);
        }
    }

    /** 关闭控制连接。重复调用是安全的。 */
    void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
