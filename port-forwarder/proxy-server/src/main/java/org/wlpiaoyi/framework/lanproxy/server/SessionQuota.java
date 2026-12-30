package org.wlpiaoyi.framework.lanproxy.server;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 服务器连接配额。用户会话、客户端控制连接和数据连接合计占用 {@code maxConcurrentSessions}。
 * 超限时拒绝新连接，已占用的名额不受影响。申请和归还必须成对出现。
 */
final class SessionQuota {
    private final int max;
    private final AtomicInteger used = new AtomicInteger();
    private final AtomicLong rejected = new AtomicLong();

    SessionQuota(int max) {
        this.max = max;
    }

    int max() {
        return max;
    }

    int used() {
        return used.get();
    }

    long rejected() {
        return rejected.get();
    }

    /**
     * 尝试占用一个名额。
     *
     * @return 未超限返回 {@code true}；已满返回 {@code false}，并累加拒绝次数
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

    /** 归还一个名额。重复归还时不会把计数降到 0 以下。 */
    void release() {
        used.updateAndGet(value -> Math.max(0, value - 1));
    }
}
