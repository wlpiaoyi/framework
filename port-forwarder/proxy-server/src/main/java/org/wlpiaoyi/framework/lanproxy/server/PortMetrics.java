package org.wlpiaoyi.framework.lanproxy.server;

import com.google.gson.Gson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按映射端口累计流量和当前连接数。停用映射时保留计数；删除映射时才丢掉该端口。
 * 每个端口一份落地文件 {@code {port}.json}：启动时读回，每天本地 0 点、管理台清零和停服时再落地。
 * 当前连接数只活在进程内，重启后从 0 开始。
 */
final class PortMetrics implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PortMetrics.class);
    /** 落地文件使用普通 Gson，避免仓库默认适配器把 Long 写成字符串。 */
    private static final Gson PERSIST_JSON = new Gson();
    private static final Pattern PORT_FILE = Pattern.compile("([1-9][0-9]{0,4})\\.json");
    private static final String LEGACY_FILE_NAME = "port-metrics.json";

    private final Path dir;
    private final Path legacyFile;
    private final Map<Integer, Counter> counters = new ConcurrentHashMap<>();
    private final Object persistLock = new Object();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "lanproxy-metrics-persist");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean closed;
    /** 只有成功读过落地文件（或确认目录为空）后，才允许把内存统计写回去。 */
    private volatile boolean ready;

    /**
     * @param configured {@code metricsFile}。目录表示按端口落地；若仍指向旧的汇总文件，则用它所在目录
     */
    PortMetrics(Path configured) {
        Path path = configured.toAbsolutePath().normalize();
        if (Files.isRegularFile(path) || path.getFileName().toString().endsWith(".json")) {
            this.dir = path.getParent();
            this.legacyFile = path;
        } else {
            this.dir = path;
            this.legacyFile = path.resolve(LEGACY_FILE_NAME);
        }
    }

    /**
     * 启动时读回上次落地的流量计数。目录里没有端口文件时从空统计开始。
     * 启动过程只读文件，不改写、不拆分旧汇总文件。
     *
     * @throws IOException 文件无法解析或字段非法
     */
    void load() throws IOException {
        if (!Files.isDirectory(dir)) {
            log.info("[lanproxy-server] metrics-dir-missing path={}", dir);
            ready = true;
            return;
        }
        int loaded = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                Matcher matcher = PORT_FILE.matcher(file.getFileName().toString());
                if (!matcher.matches()) continue;
                int filePort = Integer.parseInt(matcher.group(1));
                if (filePort < 1 || filePort > 65535) {
                    throw new IOException("Illegal metrics file name: " + file.getFileName());
                }
                loadPortFile(file, filePort);
                loaded++;
            }
        }
        if (Files.isRegularFile(legacyFile)) {
            loaded += loadLegacyFile(legacyFile);
        }
        ready = true;
        log.info("[lanproxy-server] metrics-loaded path={} ports={}", dir, loaded);
    }

    /** 映射仍存在时登记端口所属客户端。已有计数保持不变。 */
    void bind(int port, String clientId) {
        counters.compute(port, (key, current) -> {
            if (current == null) return new Counter(clientId);
            current.clientId = clientId;
            return current;
        });
    }

    /** 映射删除或对外端口更换后去掉该端口统计。停用映射时不要调用。 */
    void unbind(int port) {
        counters.remove(port);
    }

    /**
     * 启动加载映射后丢掉已经不存在的端口，避免删除后的旧计数在下次落地前一直留在内存里。
     */
    void retain(Set<Integer> ports) {
        counters.keySet().removeIf(port -> !ports.contains(port));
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

    /** 按本地时区预约下一次 0 点落地。落地后再次预约，避免夏令时把间隔算歪。 */
    void startDailyPersist() {
        scheduleNextMidnight();
        log.info("[lanproxy-server] metrics-daily-persist-ready path={} zone={}", dir, ZonedDateTime.now().getZone());
    }

    /**
     * 把当前流量计数按端口分别写入 {@code {port}.json}。当前连接数不落地。
     *
     * @param reason 日志里的落地原因，例如 {@code midnight}、{@code shutdown}、{@code reset}
     */
    void persist(String reason) {
        if (!ready) return;
        synchronized (persistLock) {
            try {
                writeSnapshot();
                log.info("[lanproxy-server] metrics-persisted reason={} path={} ports={}",
                        reason, dir, counters.size());
            } catch (IOException e) {
                log.error("[lanproxy-server] metrics-persist-failed reason={} path={} cause={}",
                        reason, dir, e.getMessage(), e);
            }
        }
    }

    private void scheduleNextMidnight() {
        if (closed) return;
        long delay = millisUntilNextMidnight();
        scheduler.schedule(() -> {
            persist("midnight");
            scheduleNextMidnight();
        }, delay, TimeUnit.MILLISECONDS);
    }

    private static long millisUntilNextMidnight() {
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime next = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone());
        return Math.max(1L, Duration.between(now, next).toMillis());
    }

    private void loadPortFile(Path file, int filePort) throws IOException {
        Map<?, ?> row = readMap(file);
        if (row.containsKey("ports")) {
            throw new IOException("Per-port metrics file must not contain ports array: " + file.getFileName());
        }
        int port = row.get("port") == null ? filePort : requiredPort(row.get("port"), file);
        if (port != filePort) {
            throw new IOException("metrics file name does not match port: " + file.getFileName());
        }
        putLoaded(port, row, file);
    }

    /**
     * 读旧版汇总文件。同一端口若已有 {@code {port}.json}，以端口文件为准。
     *
     * @return 从汇总文件新装入的端口数
     */
    private int loadLegacyFile(Path file) throws IOException {
        Map<?, ?> root = readMap(file);
        Object portsValue = root.get("ports");
        if (portsValue == null) return 0;
        if (!(portsValue instanceof List<?> ports)) {
            throw new IOException("metrics ports must be an array: " + file);
        }
        int loaded = 0;
        for (Object item : ports) {
            if (!(item instanceof Map<?, ?> row)) {
                throw new IOException("metrics port entry must be an object: " + file);
            }
            int port = requiredPort(row.get("port"), file);
            if (counters.containsKey(port)) continue;
            putLoaded(port, row, file);
            loaded++;
        }
        log.info("[lanproxy-server] metrics-legacy-loaded path={} ports={}", file, loaded);
        return loaded;
    }

    private void putLoaded(int port, Map<?, ?> row, Path file) throws IOException {
        String clientId = requiredClientId(row.get("clientId"), file);
        Counter counter = new Counter(clientId);
        counter.readBytes.set(requiredCount(row.get("readBytes"), "readBytes", file));
        counter.wroteBytes.set(requiredCount(row.get("wroteBytes"), "wroteBytes", file));
        counter.readMsgs.set(requiredCount(row.get("readMsgs"), "readMsgs", file));
        counter.wroteMsgs.set(requiredCount(row.get("wroteMsgs"), "wroteMsgs", file));
        counters.put(port, counter);
    }

    private static Map<?, ?> readMap(Path file) throws IOException {
        Map<?, ?> root;
        try {
            root = ReaderUtils.loadMap(file.toString(), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw new IOException("Cannot parse metrics file: " + file, e);
        }
        if (root == null) {
            throw new IOException("Empty metrics file: " + file);
        }
        return root;
    }

    private void writeSnapshot() throws IOException {
        Files.createDirectories(dir);
        long savedAt = System.currentTimeMillis();
        for (Map.Entry<Integer, Counter> entry : counters.entrySet()) {
            writePortFile(entry.getKey(), entry.getValue(), savedAt);
        }
        deleteRemovedPortFiles();
    }

    private void writePortFile(int port, Counter counter, long savedAt) throws IOException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("port", port);
        row.put("clientId", counter.clientId);
        row.put("readBytes", counter.readBytes.get());
        row.put("wroteBytes", counter.wroteBytes.get());
        row.put("readMsgs", counter.readMsgs.get());
        row.put("wroteMsgs", counter.wroteMsgs.get());
        row.put("savedAt", savedAt);
        Path file = dir.resolve(port + ".json");
        Path temp = dir.resolve(port + ".json.tmp");
        Files.writeString(temp, PERSIST_JSON.toJson(row), StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 映射已删除的端口文件一并去掉，避免下次启动又把旧计数读回来。停用端口仍会留下文件。 */
    private void deleteRemovedPortFiles() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                Matcher matcher = PORT_FILE.matcher(file.getFileName().toString());
                if (!matcher.matches()) continue;
                int port = Integer.parseInt(matcher.group(1));
                if (!counters.containsKey(port)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private Counter counter(int port, String clientId) {
        return counters.computeIfAbsent(port, key -> new Counter(clientId));
    }

    private static int requiredPort(Object value, Path file) throws IOException {
        Long port = parseCount(value);
        if (port != null && port >= 1 && port <= 65535) return port.intValue();
        throw new IOException("Expected port 1-65535 in metrics file: " + file);
    }

    private static String requiredClientId(Object value, Path file) throws IOException {
        if (value instanceof String text && !text.isBlank()) return text;
        throw new IOException("Expected non-blank clientId in metrics file: " + file);
    }

    private static long requiredCount(Object value, String key, Path file) throws IOException {
        Long count = parseCount(value);
        if (count != null && count >= 0) return count;
        throw new IOException("Expected non-negative integer " + key + " in metrics file: " + file);
    }

    /**
     * 读取落地计数。新文件写 JSON 数字；旧文件可能被默认 Gson 写成数字字符串，启动时两种都认。
     */
    private static Long parseCount(Object value) {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw) && raw >= 0 && raw <= Long.MAX_VALUE) {
                return (long) raw;
            }
            return null;
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                long parsed = Long.parseLong(text.trim());
                return parsed >= 0 ? parsed : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** 启动失败时只停调度，不写文件。启动阶段只允许从落地文件读回统计。 */
    void abort() {
        closed = true;
        scheduler.shutdownNow();
    }

    @Override
    public void close() {
        abort();
        if (ready) persist("shutdown");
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
