package org.wlpiaoyi.framework.forwarding.utils.socket;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 读取并校验 tunnel-client / tunnel-server 的 long 令牌。
 * 服务端名单来自独立的 {@code req-tokens.json}；客户端只读取 {@code request.json} 的 {@code req-token}。
 * 启动时加载名单。管理端变更后可通过 {@link #replaceServerTokens(List)} 整体替换内存表。
 */
public final class ForwardingRequestTokens {
    public static final String SERVER_FILE = "fw_config/tunnel/req-tokens.json";
    public static final String CLIENT_FILE = "fw_config/tunnel/request.json";

    private static Map<Long, Entry> serverTokens = Map.of();
    private static Long clientToken;

    private ForwardingRequestTokens() {}

    /** 服务端启动时加载令牌表。文件缺失或内容非法时抛出，阻止监听。 */
    public static void loadServerFile() throws IOException {
        loadServerFile(Path.of(SERVER_FILE));
    }

    public static synchronized void loadServerFile(Path path) throws IOException {
        JsonElement root = readJson(path);
        if (!root.isJsonArray()) {
            throw new IOException("Expected a JSON array in " + path);
        }
        JsonArray array = root.getAsJsonArray();
        if (array.isEmpty()) {
            throw new IOException("req-tokens.json must contain at least one token: " + path);
        }

        Map<Long, Entry> tokens = new LinkedHashMap<>();
        Map<String, Long> names = new LinkedHashMap<>();
        int enabledCount = 0;
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                throw new IOException("Each req-tokens entry must be an object in " + path);
            }
            JsonObject item = element.getAsJsonObject();
            String name = requiredName(item.get("name"), path);
            boolean enabled = requiredEnabled(item.get("enabled"), path);
            long token = requiredLong(item.get("token"), "token", path);
            if (names.putIfAbsent(name, token) != null) {
                throw new IOException("Duplicate req-tokens name '" + name + "' in " + path);
            }
            if (tokens.putIfAbsent(token, new Entry(name, enabled)) != null) {
                throw new IOException("Duplicate req-tokens token in " + path);
            }
            if (enabled) enabledCount++;
        }
        if (enabledCount == 0) {
            throw new IOException("req-tokens.json must enable at least one token: " + path);
        }
        replaceMaps(tokens);
    }

    /** 当前服务端名单快照，按加载或最近一次替换时的顺序返回。 */
    public static synchronized List<ServerToken> serverTokens() {
        List<ServerToken> snapshot = new ArrayList<>();
        for (Map.Entry<Long, Entry> item : serverTokens.entrySet()) {
            snapshot.add(new ServerToken(item.getValue().name(), item.getValue().enabled(), item.getKey()));
        }
        return List.copyOf(snapshot);
    }

    /**
     * 校验一份候选名单，不改当前内存表。
     *
     * @throws IOException 名单为空、字段非法、名称或令牌重复，或没有任何启用项
     */
    public static synchronized void validateServerTokens(List<ServerToken> next) throws IOException {
        parseServerTokens(next);
    }

    /**
     * 用一份已经校验过的名单整体替换内存表。转发线程只会看到替换前或替换后的完整表。
     *
     * @throws IOException 名单为空、字段非法、名称或令牌重复，或没有任何启用项
     */
    public static synchronized void replaceServerTokens(List<ServerToken> next) throws IOException {
        replaceMaps(parseServerTokens(next));
    }

    private static Map<Long, Entry> parseServerTokens(List<ServerToken> next) throws IOException {
        if (next == null || next.isEmpty()) {
            throw new IOException("req-tokens.json must contain at least one token");
        }
        Map<Long, Entry> tokens = new LinkedHashMap<>();
        Map<String, Long> names = new LinkedHashMap<>();
        int enabledCount = 0;
        for (ServerToken item : next) {
            if (item == null) throw new IOException("Each req-tokens entry must be an object");
            String name = item.name() == null ? "" : item.name().trim();
            if (name.isEmpty() || name.length() > 64) {
                throw new IOException("Expected name to be 1-64 characters");
            }
            if (names.putIfAbsent(name, item.token()) != null) {
                throw new IOException("Duplicate req-tokens name '" + name + "'");
            }
            if (tokens.putIfAbsent(item.token(), new Entry(name, item.enabled())) != null) {
                throw new IOException("Duplicate req-tokens token");
            }
            if (item.enabled()) enabledCount++;
        }
        if (enabledCount == 0) {
            throw new IOException("req-tokens.json must enable at least one token");
        }
        return tokens;
    }

    private static synchronized void replaceMaps(Map<Long, Entry> tokens) {
        serverTokens = Collections.unmodifiableMap(tokens);
    }

    /** 客户端启动时读取本进程令牌。缺失或非法时抛出，阻止本地端口监听。 */
    public static void loadClientToken() throws IOException {
        loadClientToken(Path.of(CLIENT_FILE));
    }

    static void loadClientToken(Path path) throws IOException {
        JsonElement root = readJson(path);
        if (!root.isJsonObject()) {
            throw new IOException("Expected a JSON object in " + path);
        }
        clientToken = requiredLong(root.getAsJsonObject().get("req-token"), "req-token", path);
    }

    public static long clientToken() {
        if (clientToken == null) {
            throw new IllegalStateException("Client req-token has not been loaded");
        }
        return clientToken;
    }

    public static synchronized int enabledCount() {
        int count = 0;
        for (Entry entry : serverTokens.values()) {
            if (entry.enabled()) count++;
        }
        return count;
    }

    public static synchronized String enabledNames() {
        StringBuilder names = new StringBuilder();
        for (Entry entry : serverTokens.values()) {
            if (!entry.enabled()) continue;
            if (!names.isEmpty()) names.append(',');
            names.append(entry.name());
        }
        return names.toString();
    }

    /**
     * 校验一帧里的令牌。未登记或已停用时拒绝，不返回令牌数值。
     */
    public static synchronized Decision authorize(long token) {
        Entry entry = serverTokens.get(token);
        if (entry == null) return Decision.unknown();
        if (!entry.enabled()) return Decision.disabled(entry.name());
        return Decision.accept(entry.name());
    }

    private static JsonElement readJson(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Cannot read token config: " + path);
        }
        try {
            return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("Cannot parse token config: " + path, e);
        }
    }

    private static String requiredName(JsonElement value, Path path) throws IOException {
        if (value instanceof JsonPrimitive primitive && primitive.isString()) {
            String name = primitive.getAsString().trim();
            if (!name.isEmpty() && name.length() <= 64) return name;
        }
        throw new IOException("Expected name to be 1-64 characters in " + path);
    }

    private static boolean requiredEnabled(JsonElement value, Path path) throws IOException {
        if (value instanceof JsonPrimitive primitive && primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        throw new IOException("Expected a boolean enabled in " + path);
    }

    static long requiredLong(JsonElement value, String field, Path path) throws IOException {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw new IOException("Expected " + field + " to be a long integer in " + path);
        }
        try {
            return new BigDecimal(primitive.getAsString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IOException("Expected " + field + " to be a long integer in " + path, e);
        }
    }

    public record Entry(String name, boolean enabled) {}

    /** 管理端维护的一条服务端令牌。{@code token} 只在进程内和配置文件中使用。 */
    public record ServerToken(String name, boolean enabled, long token) {}

    public record Decision(boolean accepted, String reason, String name) {
        static Decision accept(String name) {
            return new Decision(true, null, name);
        }

        static Decision unknown() {
            return new Decision(false, "unknown", null);
        }

        static Decision disabled(String name) {
            return new Decision(false, "disabled", name);
        }
    }
}
