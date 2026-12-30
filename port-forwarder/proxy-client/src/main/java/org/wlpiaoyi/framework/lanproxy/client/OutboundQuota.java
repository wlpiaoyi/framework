package org.wlpiaoyi.framework.lanproxy.client;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端出站配额。到内网目标的连接和到服务器的数据连接各占一个名额。
 * 超限时拒绝新的用户会话，已经建立的会话继续工作。
 */
final class OutboundQuota {
    private final int max;
    private final AtomicInteger used = new AtomicInteger();
    private final AtomicLong rejected = new AtomicLong();

    OutboundQuota(int max) {
        this.max = max;
    }

    int max() {
        return max;
    }

    long rejected() {
        return rejected.get();
    }

    /**
     * 尝试占用一个出站名额。
     *
     * @return 未超限返回 {@code true}
     */
    boolean tryAcquire() {
        while (true) {
            int current = used.get();
            if (current >= max) {
                rejected.incrementAndGet();
                return false;
            }
            if (used.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /** 归还一个出站名额。 */
    void release() {
        used.updateAndGet(value -> Math.max(0, value - 1));
    }
}
