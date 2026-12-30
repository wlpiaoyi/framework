package org.wlpiaoyi.framework.lanproxy.protocol;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 覆盖写空闲发心跳、读空闲关闭，以及有读写时不误触发。 */
public class IdleKeepAliveTest {
    /** 写空闲到期应回调心跳，且此时尚未读空闲。 */
    @Test
    public void writeIdleTriggersHeartbeat() throws Exception {
        CountDownLatch heartbeat = new CountDownLatch(1);
        CountDownLatch readIdle = new CountDownLatch(1);
        try (IdleKeepAlive keepAlive = IdleKeepAlive.tunnelMillis(120, 800, heartbeat::countDown, readIdle::countDown)) {
            keepAlive.start();
            assertTrue(heartbeat.await(2, TimeUnit.SECONDS));
            assertEquals(1, readIdle.getCount());
        }
    }

    /** 读空闲到期应关闭；期间持续 markRead 则不会关闭。 */
    @Test
    public void readIdleClosesUnlessReadsContinue() throws Exception {
        CountDownLatch readIdle = new CountDownLatch(1);
        try (IdleKeepAlive keepAlive = IdleKeepAlive.tunnelMillis(400, 200, () -> {}, readIdle::countDown)) {
            keepAlive.start();
            assertTrue(readIdle.await(2, TimeUnit.SECONDS));
        }

        CountDownLatch stayed = new CountDownLatch(1);
        try (IdleKeepAlive keepAlive = IdleKeepAlive.tunnelMillis(400, 250, () -> {}, stayed::countDown)) {
            keepAlive.start();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            while (System.nanoTime() < deadline) {
                keepAlive.markRead();
                keepAlive.markWrite();
                Thread.sleep(40);
            }
            assertEquals(1, stayed.getCount());
        }
    }

    /** 用户连接在无读写后回调关闭。 */
    @Test
    public void userIdleClosesAfterNoActivity() throws Exception {
        AtomicInteger closes = new AtomicInteger();
        CountDownLatch closed = new CountDownLatch(1);
        try (IdleKeepAlive keepAlive = IdleKeepAlive.user(1, () -> {
            closes.incrementAndGet();
            closed.countDown();
        })) {
            keepAlive.start();
            assertTrue(closed.await(3, TimeUnit.SECONDS));
            assertEquals(1, closes.get());
        }
    }
}
