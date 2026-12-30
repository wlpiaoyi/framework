package org.wlpiaoyi.framework.lanproxy.client;

/**
 * 控制连接失败或断开后的重连间隔。
 * 从 1 秒起倍增，上限 60 秒；认证成功后回到 1 秒。
 */
final class ReconnectPolicy {
    static final int INITIAL_MILLIS = 1_000;
    static final int MAX_MILLIS = 60_000;

    private int nextMillis = INITIAL_MILLIS;

    /** 控制连接认证成功后调用，下次失败从 1 秒重新计。 */
    void reset() {
        nextMillis = INITIAL_MILLIS;
    }

    /**
     * 取出本次应等待的毫秒数，并把下一次间隔倍增到上限。
     *
     * @return 本次重连前的等待时间
     */
    int nextDelayMillis() {
        int delay = nextMillis;
        nextMillis = Math.min(nextMillis * 2, MAX_MILLIS);
        return delay;
    }
}
