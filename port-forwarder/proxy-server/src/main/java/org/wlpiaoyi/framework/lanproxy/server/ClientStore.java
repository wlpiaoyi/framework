package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 按 {@code clientId} 读取 {@code dataFile/{clientId}.json}。
 * 一台服务器上每个客户端一份 JSON。启动时扫描目录并做全局校验；认证时按 {@code clientId} 再读对应文件。
 * 文件名必须与 JSON 内 {@code clientId} 一致。服务器文件只保存 {@code tokenHash}，不保存 token 明文。
 */
final class ClientStore {
    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9-]+");
    private static final Pattern TOKEN_HASH = Pattern.compile("[0-9a-fA-F]{64}");

    private final Path dataDir;

    ClientStore(Path dataDir) {
        this.dataDir = dataDir.toAbsolutePath().normalize();
    }

    /**
     * 查找客户端认证记录。
     *
     * @return 文件不存在或 {@code clientId} 含非法字符时返回空；文件存在但内容非法时抛出
     * @throws IOException JSON 无法解析、缺少字段，或文件名与 {@code clientId} 不一致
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
     * 扫描 {@code dataFile} 下全部客户端 JSON，并检查全局唯一性。
     *
     * @throws IOException 任一文件无法解析、文件名与 {@code clientId} 不一致、映射字段非法，
     *                     或 {@code inetPort} / {@code tokenHash} 在多个客户端之间重复
     */
    List<ClientRecord> loadAll() throws IOException {
        List<ClientRecord> records = new ArrayList<>();
        Map<Integer, String> inetPorts = new HashMap<>();
        Map<String, String> tokenHashes = new HashMap<>();
        Set<String> clientIds = new HashSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dataDir, "*.json")) {
            for (Path file : stream) {
                String fileName = file.getFileName().toString();
                String clientId = fileName.substring(0, fileName.length() - ".json".length());
                if (!CLIENT_ID.matcher(clientId).matches()) {
                    throw new IOException("Illegal client file name: " + fileName);
                }
                ClientRecord record = read(file, clientId);
                if (!clientIds.add(record.clientId())) {
                    throw new IOException("Duplicate clientId: " + record.clientId());
                }
                String previousHashOwner = tokenHashes.putIfAbsent(record.tokenHash().toLowerCase(), record.clientId());
                if (previousHashOwner != null) {
                    throw new IOException("Duplicate tokenHash in " + fileName + " and " + previousHashOwner + ".json");
                }
                for (Mapping mapping : record.mappings()) {
                    String previousPortOwner = inetPorts.putIfAbsent(mapping.inetPort(), record.clientId());
                    if (previousPortOwner != null) {
                        throw new IOException("Duplicate inetPort " + mapping.inetPort()
                                + " in " + previousPortOwner + ".json and " + fileName);
                    }
                }
                records.add(record);
            }
        }
        return List.copyOf(records);
    }

    private ClientRecord read(Path file, String expectedClientId) throws IOException {
        Map<?, ?> json;
        try {
            json = ReaderUtils.loadMap(file.toString(), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw new IOException("Cannot parse client file: " + file.getFileName(), e);
        }
        if (json == null) {
            throw new IOException("Empty client file: " + file.getFileName());
        }
        if (json.containsKey("token")) {
            throw new IOException("Client file must not contain token plaintext: " + file.getFileName());
        }
        Object idValue = json.get("clientId");
        if (!(idValue instanceof String fileClientId) || !expectedClientId.equals(fileClientId)) {
            throw new IOException("clientId does not match file name: " + file.getFileName());
        }
        requiredName(json.get("name"), file);
        Object hashValue = json.get("tokenHash");
        if (!(hashValue instanceof String tokenHash) || tokenHash.isBlank()) {
            throw new IOException("Missing tokenHash in " + file.getFileName());
        }
        if (!TOKEN_HASH.matcher(tokenHash.trim()).matches()) {
            throw new IOException("tokenHash must be 64 hex characters in " + file.getFileName());
        }
        return new ClientRecord(expectedClientId, tokenHash.trim(), readMappings(expectedClientId, json.get("mappings"), file));
    }

    private static List<Mapping> readMappings(String clientId, Object value, Path file) throws IOException {
        if (value == null) return List.of();
        if (!(value instanceof List<?> list)) {
            throw new IOException("mappings must be an array in " + file.getFileName());
        }
        List<Mapping> mappings = new ArrayList<>();
        Set<Integer> portsInFile = new HashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IOException("mapping entry must be an object in " + file.getFileName());
            }
            String name = requiredString(map, "name", file);
            int inetPort = requiredPort(map.get("inetPort"), "inetPort", file);
            String lanHost = requiredString(map, "lanHost", file);
            int lanPort = requiredPort(map.get("lanPort"), "lanPort", file);
            if (!portsInFile.add(inetPort)) {
                throw new IOException("Duplicate inetPort " + inetPort + " in " + file.getFileName());
            }
            mappings.add(new Mapping(clientId, name, inetPort, lanHost, lanPort));
        }
        return List.copyOf(mappings);
    }

    private static void requiredName(Object value, Path file) throws IOException {
        if (value instanceof String text && !text.isBlank()) return;
        throw new IOException("Expected non-blank name in " + file.getFileName());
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
