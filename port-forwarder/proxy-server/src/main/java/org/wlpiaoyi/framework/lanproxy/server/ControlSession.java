package org.wlpiaoyi.framework.lanproxy.server;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一条已通过 token 校验的控制连接。
 * {@link #close()} 可被读循环结束和进程退出并发调用，只会真正关闭一次 socket。
 */
final class ControlSession {
    private final String clientId;
    private final SSLSocket socket;
    private final AtomicBoolean closed = new AtomicBoolean();

    ControlSession(String clientId, SSLSocket socket) {
        this.clientId = clientId;
        this.socket = socket;
    }

    String clientId() {
        return clientId;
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
