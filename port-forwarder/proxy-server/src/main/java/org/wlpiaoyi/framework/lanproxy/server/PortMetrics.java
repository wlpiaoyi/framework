package org.wlpiaoyi.framework.lanproxy.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按映射端口在内存中累计流量和当前连接数。进程重启后清零。
 * 清零接口只重置字节和次数，保留当前连接数。
 */
final class PortMetrics {
    private final Map<Integer, Counter> counters = new ConcurrentHashMap<>();

    /** 映射开始监听时登记端口所属客户端。 */
    void bind(int port, String clientId) {
        counters.compute(port, (key, current) -> {
            if (current == null) return new Counter(clientId);
            current.clientId = clientId;
            return current;
        });
    }

    /** 映射停止监听后去掉该端口统计。 */
    void unbind(int port) {
        counters.remove(port);
    }

    void channelOpen(int port, String clientId) {
        counter(port, clientId).channels.incrementAndGet();
    }

    void channelClose(int port) {
        Counter counter = counters.get(port);
        if (counter != null) {
            counter.channels.updateAndGet(value -> Math.max(0, value - 1));
        }
    }

    void addRead(int port, String clientId, int bytes) {
        if (bytes <= 0) return;
        Counter counter = counter(port, clientId);
        counter.readBytes.addAndGet(bytes);
        counter.readMsgs.incrementAndGet();
    }

    void addWrite(int port, String clientId, int bytes) {
        if (bytes <= 0) return;
        Counter counter = counter(port, clientId);
        counter.wroteBytes.addAndGet(bytes);
        counter.wroteMsgs.incrementAndGet();
    }

    /**
     * @param reset {@code true} 时在取样后清零流量计数
     * @return 已产生流量或当前仍有连接的端口
     */
    List<Map<String, Object>> snapshot(boolean reset) {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<Integer, Counter> entry : counters.entrySet()) {
            Counter counter = entry.getValue();
            long readBytes = reset ? counter.readBytes.getAndSet(0) : counter.readBytes.get();
            long wroteBytes = reset ? counter.wroteBytes.getAndSet(0) : counter.wroteBytes.get();
            long readMsgs = reset ? counter.readMsgs.getAndSet(0) : counter.readMsgs.get();
            long wroteMsgs = reset ? counter.wroteMsgs.getAndSet(0) : counter.wroteMsgs.get();
            int channels = counter.channels.get();
            if (!reset && readBytes == 0 && wroteBytes == 0 && readMsgs == 0 && wroteMsgs == 0 && channels == 0) {
                continue;
            }
            rows.add(Map.of(
                    "port", entry.getKey(),
                    "clientId", counter.clientId,
                    "readBytes", readBytes,
                    "wroteBytes", wroteBytes,
                    "readMsgs", readMsgs,
                    "wroteMsgs", wroteMsgs,
                    "channels", channels,
                    "timestamp", now
            ));
        }
        return rows;
    }

    private Counter counter(int port, String clientId) {
        return counters.computeIfAbsent(port, key -> new Counter(clientId));
    }

    private static final class Counter {
        volatile String clientId;
        final AtomicLong readBytes = new AtomicLong();
        final AtomicLong wroteBytes = new AtomicLong();
        final AtomicLong readMsgs = new AtomicLong();
        final AtomicLong wroteMsgs = new AtomicLong();
        final AtomicInteger channels = new AtomicInteger();

        Counter(String clientId) {
            this.clientId = clientId;
        }
    }
}
