package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 按 {@code clientId} 读取 {@code dataFile/{clientId}.json}。
 * 认证时按需加载，不在这里维护在线状态。文件名必须与 JSON 内 {@code clientId} 一致。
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
        if (!file.startsWith(dataDir)) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Map<?, ?> json = ReaderUtils.loadMap(file.toString(), StandardCharsets.UTF_8);
        if (json == null) {
            throw new IOException("Empty client file: " + file.getFileName());
        }
        Object idValue = json.get("clientId");
        if (!(idValue instanceof String fileClientId) || !clientId.equals(fileClientId)) {
            throw new IOException("clientId does not match file name: " + file.getFileName());
        }
        Object hashValue = json.get("tokenHash");
        if (!(hashValue instanceof String tokenHash) || tokenHash.isBlank()) {
            throw new IOException("Missing tokenHash in " + file.getFileName());
        }
        return Optional.of(new ClientRecord(clientId, tokenHash));
    }
}
