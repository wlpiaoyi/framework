package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按进程读取 UTF-8 JSON；仅 request 需要展开端口映射。
 * 主文件从 {@code dict} 取路由，include 文件则直接在顶层写端口和可选的下一层 {@code include}。
 * 展开过程中不修改进程当前配置；所有文件及路由验证通过后才返回合并结果。
 */
final class ForwardingConfigLoader {
    private static final String INCLUDE = "include";

    private final Map<String, Map<?, ?>> routes = new LinkedHashMap<>();
    /** 保存各端口首次出现的来源，用于报告跨文件的重复定义。 */
    private final Map<String, Path> routeSources = new LinkedHashMap<>();
    /** 当前递归栈用于检测循环；已完整展开的文件单独记录，多个分支引用同一文件时只展开一次。 */
    private final Set<Path> visiting = new LinkedHashSet<>();
    private final Set<Path> loaded = new HashSet<>();

    private ForwardingConfigLoader() {}

    static Map<?, ?> load(Path path, ForwardUtils.ConfigSide side) throws IOException {
        Map<?, ?> config = readObject(path);
        if (side == ForwardUtils.ConfigSide.TUNNEL_RESPONSE) {
            return Collections.unmodifiableMap(config);
        }
        if (!(config.get("dict") instanceof Map<?, ?> dict)) {
            throw new IOException("Expected a dict object in forwarding config: " + path);
        }

        var loader = new ForwardingConfigLoader();
        loader.merge(path.toRealPath(), dict);
        Map<Object, Object> merged = new LinkedHashMap<>(config);
        merged.put("dict", Collections.unmodifiableMap(loader.routes));
        return Collections.unmodifiableMap(merged);
    }

    private static Map<?, ?> readObject(Path path) throws IOException {
        Map<?, ?> config;
        try {
            config = ReaderUtils.loadMap(path.toString(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            throw new IOException("Cannot read forwarding config: " + path, e);
        }
        if (config == null) throw new IOException("Empty forwarding config: " + path);
        return config;
    }

    private void merge(Path file, Map<?, ?> dict) throws IOException {
        visiting.add(file);
        try {
            // 先收集本文件路由，再按数组顺序递归处理 include；重复端口报错，不靠顺序覆盖。
            for (var entry : dict.entrySet()) {
                if (!INCLUDE.equals(entry.getKey())) {
                    addRoute(file, entry.getKey().toString(), entry.getValue());
                }
            }
            if (dict.containsKey(INCLUDE)) {
                if (!(dict.get(INCLUDE) instanceof List<?> includes)) {
                    throw new IOException("Expected an include array in " + file);
                }
                for (Object entry : includes) include(file, entry);
            }
            loaded.add(file);
        } finally {
            visiting.remove(file);
        }
    }

    private void include(Path owner, Object entry) throws IOException {
        if (!(entry instanceof String name) || name.isBlank()) {
            throw new IOException("Expected a non-empty path in include array in " + owner);
        }
        Path included;
        try {
            // 路径相对于声明该条 include 的文件；真实路径让不同写法指向同一个文件时可正确识别。
            included = owner.getParent().resolve(name).toRealPath();
        } catch (IOException | InvalidPathException e) {
            throw new IOException("Cannot resolve include '" + name + "' in " + owner, e);
        }
        if (visiting.contains(included)) {
            throw new IOException("Circular forwarding include: " + visiting + " -> " + included);
        }
        if (!loaded.contains(included)) merge(included, readObject(included));
    }

    private void addRoute(Path file, String key, Object value) throws IOException {
        int port;
        try {
            port = Integer.parseInt(key);
        } catch (NumberFormatException e) {
            throw new IOException("Invalid listen port '" + key + "' in " + file, e);
        }
        if (port < 1 || port > 65535) {
            throw new IOException("Invalid listen port '" + key + "' in " + file + "; expected 1 to 65535");
        }
        if (!(value instanceof Map<?, ?> route) || !(route.get("host") instanceof String host) || host.isBlank()) {
            throw new IOException("Expected a route object with a non-empty host for port " + port + " in " + file);
        }
        // 将端口规范化为十进制字符串，避免例如 08080 和 8080 被当成两个监听端口。
        String normalized = Integer.toString(port);
        Path previous = routeSources.putIfAbsent(normalized, file);
        if (previous != null) {
            throw new IOException("Duplicate forwarding listen port " + port + " in " + previous + " and " + file);
        }
        routes.put(normalized, Collections.unmodifiableMap(route));
    }
}
