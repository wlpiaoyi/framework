package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 按 {@code clientId} 读取 {@code dataFile/{clientId}.json}。
 * 认证时按需加载；启动映射监听时扫描目录。文件名必须与 JSON 内 {@code clientId} 一致。
 */
final class ClientStore {
    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9-]+");

    private final Path dataDir;

    ClientStore(Path dataDir) {
        this.dataDir = dataDir.toAbsolutePath().normalize();
    }

    /**
     * 查找客户端认证记录。
     *
     * @return 文件不存在或 {@code clientId} 含非法字符时返回空；文件存在但内容非法时抛出
     * @throws IOException JSON 无法解析、缺少 {@code tokenHash}，或文件名与 {@code clientId} 不一致
     */
    Optional<ClientRecord> find(String clientId) throws IOException {
        if (clientId == null || !CLIENT_ID.matcher(clientId).matches()) {
            return Optional.empty();
        }
        Path file = dataDir.resolve(clientId + ".json").normalize();
        // 防止 clientId 拼出目录穿越路径。
        if (!file.startsWith(dataDir) || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        return Optional.of(read(file, clientId));
    }

    /**
     * 扫描 {@code dataFile} 下全部客户端 JSON。
     *
     * @throws IOException 任一文件无法解析、文件名与 {@code clientId} 不一致，或映射字段非法
     */
    List<ClientRecord> loadAll() throws IOException {
        List<ClientRecord> records = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dataDir, "*.json")) {
            for (Path file : stream) {
                String fileName = file.getFileName().toString();
                String clientId = fileName.substring(0, fileName.length() - ".json".length());
                if (!CLIENT_ID.matcher(clientId).matches()) {
                    throw new IOException("Illegal client file name: " + fileName);
                }
                records.add(read(file, clientId));
            }
        }
        return records;
    }

    private ClientRecord read(Path file, String expectedClientId) throws IOException {
        Map<?, ?> json = ReaderUtils.loadMap(file.toString(), StandardCharsets.UTF_8);
        if (json == null) {
            throw new IOException("Empty client file: " + file.getFileName());
        }
        Object idValue = json.get("clientId");
        if (!(idValue instanceof String fileClientId) || !expectedClientId.equals(fileClientId)) {
            throw new IOException("clientId does not match file name: " + file.getFileName());
        }
        Object hashValue = json.get("tokenHash");
        if (!(hashValue instanceof String tokenHash) || tokenHash.isBlank()) {
            throw new IOException("Missing tokenHash in " + file.getFileName());
        }
        return new ClientRecord(expectedClientId, tokenHash, readMappings(expectedClientId, json.get("mappings"), file));
    }

    private static List<Mapping> readMappings(String clientId, Object value, Path file) throws IOException {
        if (value == null) return List.of();
        if (!(value instanceof List<?> list)) {
            throw new IOException("mappings must be an array in " + file.getFileName());
        }
        List<Mapping> mappings = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IOException("mapping entry must be an object in " + file.getFileName());
            }
            String name = requiredString(map, "name", file);
            int inetPort = requiredPort(map.get("inetPort"), "inetPort", file);
            String lanHost = requiredString(map, "lanHost", file);
            int lanPort = requiredPort(map.get("lanPort"), "lanPort", file);
            mappings.add(new Mapping(clientId, name, inetPort, lanHost, lanPort));
        }
        return List.copyOf(mappings);
    }

    private static String requiredString(Map<?, ?> map, String key, Path file) throws IOException {
        Object value = map.get(key);
        if (value instanceof String text && !text.isBlank()) return text;
        throw new IOException("Expected non-blank " + key + " in " + file.getFileName());
    }

    private static int requiredPort(Object value, String key, Path file) throws IOException {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) {
                int port = (int) raw;
                if (port >= 1 && port <= 65535) return port;
            }
        }
        throw new IOException("Expected port 1-65535 for " + key + " in " + file.getFileName());
    }
}
