package org.wlpiaoyi.framework.lanproxy.protocol;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一条连接上的空闲检测。
 * <p>
 * 隧道连接：写空闲到期触发心跳；读空闲到期关闭连接。
 * 用户连接：在设定时间内既无读也无写时关闭，不发送心跳。
 * 调用方在完整读到一帧或一块业务字节后 {@link #markRead()}，写出成功后 {@link #markWrite()}。
 * 检测跑在虚拟线程上；{@link #close()} 后不再回调。
 * </p>
 */
public final class IdleKeepAlive implements AutoCloseable {
    private final long writeIdleNanos;
    private final long readIdleNanos;
    private final boolean activityIdle;
    private final Runnable onWriteIdle;
    private final Runnable onReadIdle;
    private final long checkIntervalMillis;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile long lastReadNanos = System.nanoTime();
    private volatile long lastWriteNanos = System.nanoTime();
    private volatile Thread worker;

    private IdleKeepAlive(long writeIdleMillis, long readIdleMillis, boolean activityIdle,
                          Runnable onWriteIdle, Runnable onReadIdle) {
        if (readIdleMillis < 1) {
            throw new IllegalArgumentException("readIdleMillis must be positive");
        }
        if (!activityIdle && writeIdleMillis < 1) {
            throw new IllegalArgumentException("writeIdleMillis must be positive");
        }
        this.writeIdleNanos = writeIdleMillis * 1_000_000L;
        this.readIdleNanos = readIdleMillis * 1_000_000L;
        this.activityIdle = activityIdle;
        this.onWriteIdle = onWriteIdle;
        this.onReadIdle = Objects.requireNonNull(onReadIdle, "onReadIdle");
        long basis = activityIdle ? readIdleMillis : Math.min(writeIdleMillis, readIdleMillis);
        this.checkIntervalMillis = Math.max(20L, Math.min(1_000L, basis / 4L));
    }

    /**
     * 控制连接或数据连接的保活。
     *
     * @param writeIdleSeconds 写空闲后发送心跳的秒数
     * @param readIdleSeconds  读空闲后关闭连接的秒数
     * @param onWriteIdle      写空闲回调，通常发送 {@code HEARTBEAT}
     * @param onReadIdle       读空闲回调，通常关闭该连接
     */
    public static IdleKeepAlive tunnel(int writeIdleSeconds, int readIdleSeconds,
                                       Runnable onWriteIdle, Runnable onReadIdle) {
        return new IdleKeepAlive(
                writeIdleSeconds * 1000L,
                readIdleSeconds * 1000L,
                false,
                Objects.requireNonNull(onWriteIdle, "onWriteIdle"),
                onReadIdle);
    }

    /**
     * 与 {@link #tunnel(int, int, Runnable, Runnable)} 相同，超时单位为毫秒，供短超时测试使用。
     */
    public static IdleKeepAlive tunnelMillis(long writeIdleMillis, long readIdleMillis,
                                             Runnable onWriteIdle, Runnable onReadIdle) {
        return new IdleKeepAlive(
                writeIdleMillis,
                readIdleMillis,
                false,
                Objects.requireNonNull(onWriteIdle, "onWriteIdle"),
                onReadIdle);
    }

    /**
     * 映射端口上的外部用户连接。超时时间内既无读也无写则回调关闭。
     *
     * @param idleSeconds 无读写的秒数
     * @param onIdle      空闲关闭回调
     */
    public static IdleKeepAlive user(int idleSeconds, Runnable onIdle) {
        return new IdleKeepAlive(0L, idleSeconds * 1000L, true, null, onIdle);
    }

    /** 启动检测线程。重复调用只会启动一次。 */
    public synchronized void start() {
        if (closed.get() || worker != null) return;
        lastReadNanos = System.nanoTime();
        lastWriteNanos = System.nanoTime();
        worker = Thread.ofVirtual().name("lanproxy-idle").start(this::loop);
    }

    /** 记录一次成功读取。 */
    public void markRead() {
        lastReadNanos = System.nanoTime();
    }

    /** 记录一次成功写出。 */
    public void markWrite() {
        lastWriteNanos = System.nanoTime();
    }

    private void loop() {
        while (!closed.get()) {
            try {
                Thread.sleep(checkIntervalMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (closed.get()) return;
            long now = System.nanoTime();
            if (activityIdle) {
                long lastActivity = Math.max(lastReadNanos, lastWriteNanos);
                if (now - lastActivity >= readIdleNanos) {
                    fireReadIdle();
                    return;
                }
                continue;
            }
            if (now - lastReadNanos >= readIdleNanos) {
                fireReadIdle();
                return;
            }
            if (now - lastWriteNanos >= writeIdleNanos) {
                try {
                    onWriteIdle.run();
                    markWrite();
                } catch (RuntimeException e) {
                    fireReadIdle();
                    return;
                }
            }
        }
    }

    private void fireReadIdle() {
        if (!closed.compareAndSet(false, true)) return;
        onReadIdle.run();
    }

    /** 停止检测。连接正常关闭时调用，避免再发心跳或重复关闭。 */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
