package org.wlpiaoyi.framework.tunnel.server.web;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按令牌名称累计上下行业务字节。启动时只读落地文件；0 点、清零和停服时再写回。
 */
final class TokenMetrics implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TokenMetrics.class);
    private static final Gson PERSIST_JSON = new Gson();

    private final Path dir;
    private final Object persistLock;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "fw-token-metrics-persist");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean closed;
    private volatile boolean ready;

    TokenMetrics(Path dir, Object persistLock) {
        this.dir = dir;
        this.persistLock = persistLock;
    }

    void load() throws IOException {
        if (!Files.isDirectory(dir)) {
            log.info("[fw-res] token-metrics-dir-missing path={}", dir);
            ready = true;
            return;
        }
        int loaded = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                loadFile(file);
                loaded++;
            }
        }
        ready = true;
        log.info("[fw-res] token-metrics-loaded path={} names={}", dir, loaded);
    }

    void retain(Set<String> names) {
        counters.keySet().removeIf(name -> !names.contains(name));
        for (String name : names) {
            counters.computeIfAbsent(name, key -> new Counter());
        }
    }

    void ensure(String name) {
        counters.computeIfAbsent(name, key -> new Counter());
    }

    void rename(String oldName, String newName) {
        Counter counter = counters.remove(oldName);
        counters.put(newName, counter == null ? new Counter() : counter);
    }

    void remove(String name) {
        counters.remove(name);
    }

    void addUp(String name, long bytes) {
        if (name == null || bytes <= 0) return;
        counter(name).upBytes.addAndGet(bytes);
    }

    void addDown(String name, long bytes) {
        if (name == null || bytes <= 0) return;
        counter(name).downBytes.addAndGet(bytes);
    }

    long upBytes(String name) {
        Counter counter = counters.get(name);
        return counter == null ? 0 : counter.upBytes.get();
    }

    long downBytes(String name) {
        Counter counter = counters.get(name);
        return counter == null ? 0 : counter.downBytes.get();
    }

    void reset(String name) throws IOException {
        Counter counter = counter(name);
        counter.upBytes.set(0);
        counter.downBytes.set(0);
        persistOne(name, counter);
    }

    void startDailyPersist() {
        scheduleNextMidnight();
        log.info("[fw-res] token-metrics-daily-persist-ready path={} zone={}", dir, ZonedDateTime.now().getZone());
    }

    void persist(String reason) {
        if (!ready) return;
        synchronized (persistLock) {
            try {
                writeAll();
                log.info("[fw-res] token-metrics-persisted reason={} path={} names={}", reason, dir, counters.size());
            } catch (IOException e) {
                log.error("[fw-res] token-metrics-persist-failed reason={} path={} cause={}",
                        reason, dir, e.getMessage(), e);
            }
        }
    }

    void abort() {
        closed = true;
        scheduler.shutdownNow();
    }

    @Override
    public void close() {
        abort();
        if (ready) persist("shutdown");
    }

    private void scheduleNextMidnight() {
        if (closed) return;
        scheduler.schedule(() -> {
            persist("midnight");
            scheduleNextMidnight();
        }, millisUntilNextMidnight(), TimeUnit.MILLISECONDS);
    }

    private static long millisUntilNextMidnight() {
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime next = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone());
        return Math.max(1L, Duration.between(now, next).toMillis());
    }

    private void loadFile(Path file) throws IOException {
        JsonObject row;
        try {
            JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) throw new IOException("metrics file must be an object: " + file.getFileName());
            row = root.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Cannot parse metrics file: " + file, e);
        }
        String name = requiredName(row.get("name"), file);
        String decoded = decodeFileName(file.getFileName().toString());
        if (decoded != null && !decoded.equals(name)) {
            throw new IOException("metrics file name does not match token name: " + file.getFileName());
        }
        Counter counter = new Counter();
        counter.upBytes.set(requiredCount(row.get("upBytes"), "upBytes", file));
        counter.downBytes.set(requiredCount(row.get("downBytes"), "downBytes", file));
        counters.put(name, counter);
    }

    private void writeAll() throws IOException {
        Files.createDirectories(dir);
        for (Map.Entry<String, Counter> entry : counters.entrySet()) {
            writeFile(entry.getKey(), entry.getValue());
        }
        deleteRemovedFiles();
    }

    private void persistOne(String name, Counter counter) throws IOException {
        synchronized (persistLock) {
            Files.createDirectories(dir);
            writeFile(name, counter);
        }
    }

    private void writeFile(String name, Counter counter) throws IOException {
        JsonObject row = new JsonObject();
        row.addProperty("name", name);
        row.addProperty("upBytes", counter.upBytes.get());
        row.addProperty("downBytes", counter.downBytes.get());
        Path file = dir.resolve(fileName(name));
        Path temp = dir.resolve(fileName(name) + ".tmp");
        Files.writeString(temp, PERSIST_JSON.toJson(row), StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void deleteRemovedFiles() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                String decoded = decodeFileName(file.getFileName().toString());
                if (decoded != null && !counters.containsKey(decoded)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private Counter counter(String name) {
        return counters.computeIfAbsent(name, key -> new Counter());
    }

    static String fileName(String name) {
        StringBuilder encoded = new StringBuilder();
        for (byte value : name.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = value & 0xff;
            if (isUnreserved(unsigned)) encoded.append((char) unsigned);
            else encoded.append('%').append(String.format("%02X", unsigned));
        }
        return encoded.append(".json").toString();
    }

    private static String decodeFileName(String fileName) {
        if (!fileName.endsWith(".json")) return null;
        try {
            return URLDecoder.decode(fileName.substring(0, fileName.length() - 5), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isUnreserved(int value) {
        return (value >= 'a' && value <= 'z')
                || (value >= 'A' && value <= 'Z')
                || (value >= '0' && value <= '9')
                || value == '-' || value == '_' || value == '.';
    }

    private static String requiredName(JsonElement value, Path file) throws IOException {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String name = value.getAsString().trim();
            if (!name.isEmpty() && name.length() <= 64) return name;
        }
        throw new IOException("Expected token name in metrics file: " + file.getFileName());
    }

    private static long requiredCount(JsonElement value, String key, Path file) throws IOException {
        Long count = parseCount(value);
        if (count != null && count >= 0) return count;
        throw new IOException("Expected non-negative integer " + key + " in metrics file: " + file.getFileName());
    }

    private static Long parseCount(JsonElement value) {
        if (value == null || !value.isJsonPrimitive()) return null;
        try {
            if (value.getAsJsonPrimitive().isNumber() || value.getAsJsonPrimitive().isString()) {
                return new BigDecimal(value.getAsString()).longValueExact();
            }
        } catch (NumberFormatException | ArithmeticException ignored) {
            return null;
        }
        return null;
    }

    private static final class Counter {
        final AtomicLong upBytes = new AtomicLong();
        final AtomicLong downBytes = new AtomicLong();
    }
}
