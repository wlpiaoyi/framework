package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.wlpiaoyi.framework.utils.MapUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * request 侧各转发监听端口的连接数与流量统计（用于控制台监控面板）。
 * <p>
 * 仅在 {@code outputMode=dashboard} 时生效，为 {@link ForwardingConsoleDashboard} 提供数据源。
 * 连接事件同步更新端口和全局计数，字节数分别并发累加。
 * 面板的数据只用于观察，不参与会话准入；采样期间各端口仍可继续更新。
 * </p>
 */
public final class ForwardingPortStats {

    /** 监听端口状态枚举 */
    public enum ListenState {
        /** 已配置端口，但尚未收到监听成功或失败的通知 */
        PENDING,
        /** 已成功 bind 并处于 accept 循环 */
        RUNNING,
        /** bind 失败或监听线程已退出 */
        STOPPED
    }

    /** 单条端口统计记录 */
    public static final class Row {
        public final int port;
        public volatile String name;
        /** 当前活跃连接数 */
        public final AtomicInteger connections = new AtomicInteger();
        /** 历史峰值连接数 */
        public volatile int peakConnections;
        /** 累计上行业务字节（本地应用 → Hub，不含帧头和 TLS 开销） */
        public final LongAdder bytesUp = new LongAdder();
        /** 累计下行业务字节（Hub → 本地应用，不含帧头和 TLS 开销） */
        public final LongAdder bytesDown = new LongAdder();
        /** 累计连接异常次数 */
        public final LongAdder errors = new LongAdder();
        public volatile ListenState listenState = ListenState.PENDING;

        // 内部快照字段，用于计算速率
        volatile long snapUp;
        volatile long snapDown;
        volatile long snapTimeNanos;
        /** 上行速率（字节/秒），由控制台面板定时任务每秒更新 */
        public volatile double upRateBps;
        /** 下行速率（字节/秒），由控制台面板定时任务每秒更新 */
        public volatile double downRateBps;

        Row(int port, String name) {
            this.port = port;
            this.name = name == null ? "-" : name;
        }
    }

    /** 按端口索引的统计表 */
    private static final ConcurrentHashMap<Integer, Row> BY_PORT = new ConcurrentHashMap<>();
    private static final ConnectionCounts CONNECTIONS = new ConnectionCounts();

    record ConnectionTotals(int active, int peak) {}

    /** 按连接事件更新总峰值，不能将各端口在不同时刻的峰值相加。 */
    static final class ConnectionCounts {
        private int active;
        private int peak;

        synchronized void open(Row row) {
            int current = row.connections.get() + 1;
            row.peakConnections = Math.max(row.peakConnections, current);
            row.connections.set(current);
            peak = Math.max(peak, ++active);
        }

        synchronized void close(Row row) {
            if (row.connections.get() > 0) {
                row.connections.decrementAndGet();
                active--;
            }
        }

        synchronized ConnectionTotals snapshot() {
            return new ConnectionTotals(active, peak);
        }
    }

    static ConnectionTotals snapshotConnectionTotals() {
        return CONNECTIONS.snapshot();
    }

    private ForwardingPortStats() {
        // 工具类禁止实例化
    }

    /**
     * 从配置字典 {@code dict} 初始化端口统计行。
     * <p>
     * 读取每个端口的 {@code name} 字段作为展示名称。
     * </p>
     */
    @SuppressWarnings("rawtypes")
    public static void initFromDict() {
        Map dict = ForwardUtils.getDict();
        if (dict == null || dict.isEmpty()) {
            return;
        }
        for (Object ko : dict.keySet()) {
            int port = Integer.parseInt(ko.toString());
            Map entry = MapUtils.getMap(dict, ko);
            String name = entry == null ? "-" : MapUtils.getString(entry, "name", "-");
            BY_PORT.compute(port, (p, row) -> {
                if (row == null) {
                    return new Row(p, name);
                }
                row.name = name;
                return row;
            });
        }
    }

    /** 标记指定端口监听已启动 */
    public static void markListenRunning(int port) {
        if (ForwardUtils.isDashboardEnabled()) {
            Row r = BY_PORT.get(port);
            if (r != null) {
                r.listenState = ListenState.RUNNING;
            }
        }
    }

    /** 标记指定端口监听已停止 */
    public static void markListenStopped(int port) {
        if (ForwardUtils.isDashboardEnabled()) {
            Row r = BY_PORT.get(port);
            if (r != null) {
                r.listenState = ListenState.STOPPED;
            }
        }
    }

    /** 指定端口新增一个连接，并更新峰值 */
    public static void onConnectionOpen(int port) {
        if (ForwardUtils.isDashboardEnabled()) {
            Row r = BY_PORT.get(port);
            if (r != null) {
                CONNECTIONS.open(r);
            }
        }
    }

    /** 指定端口减少一个连接（不会减到负数） */
    public static void onConnectionClose(int port) {
        if (ForwardUtils.isDashboardEnabled()) {
            Row r = BY_PORT.get(port);
            if (r != null) {
                CONNECTIONS.close(r);
            }
        }
    }

    /** 指定端口记录一次连接异常 */
    public static void onConnectionError(int port) {
        if (ForwardUtils.isDashboardEnabled()) {
            Row r = BY_PORT.get(port);
            if (r != null) {
                r.errors.increment();
            }
        }
    }

    /** 为指定端口增加上行字节统计 */
    public static void addBytesUp(int port, int len) {
        if (len <= 0 || !ForwardUtils.isDashboardEnabled()) {
            return;
        }
        Row r = BY_PORT.get(port);
        if (r != null) {
            r.bytesUp.add(len);
        }
    }

    /** 为指定端口增加下行字节统计 */
    public static void addBytesDown(int port, int len) {
        if (len <= 0 || !ForwardUtils.isDashboardEnabled()) {
            return;
        }
        Row r = BY_PORT.get(port);
        if (r != null) {
            r.bytesDown.add(len);
        }
    }

    /** 按端口排序的行列表快照；行对象仍在更新，不代表所有字段取自同一时刻。 */
    public static List<Row> snapshotRowsSorted() {
        List<Row> list = new ArrayList<>(BY_PORT.values());
        list.sort(Comparator.comparingInt(r -> r.port));
        return list;
    }

    /**
     * 计算各端口上下行速率（字节/秒）。
     * <p>
     * 由 {@link ForwardingConsoleDashboard} 约每秒调用一次。按两次采样间的实际单调时钟间隔
     * 计算字节/秒，避免渲染延迟或系统时间调整扭曲速率；首次采样只建立基线。
     * </p>
     */
    static void tickRates() {
        long now = System.nanoTime();
        for (Row r : BY_PORT.values()) {
            long up = r.bytesUp.sum();
            long down = r.bytesDown.sum();
            long t0 = r.snapTimeNanos;
            if (t0 == 0L) {
                r.snapUp = up;
                r.snapDown = down;
                r.snapTimeNanos = now;
                r.upRateBps = 0;
                r.downRateBps = 0;
                continue;
            }
            double sec = (now - t0) / 1_000_000_000.0;
            if (sec < 1e-6) {
                sec = 1e-6;
            }
            r.upRateBps = (up - r.snapUp) / sec;
            r.downRateBps = (down - r.snapDown) / sec;
            r.snapUp = up;
            r.snapDown = down;
            r.snapTimeNanos = now;
        }
    }
}
