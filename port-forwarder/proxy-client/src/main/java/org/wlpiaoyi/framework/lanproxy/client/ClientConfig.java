package org.wlpiaoyi.framework.lanproxy.client;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code proxy-client} 启动配置。默认文件是 {@code fw_config/lanproxy/client.json}，也可指定另一份客户端配置。
 * 这里只保留接入服务器所需的身份、地址和信任库。出现映射表字段时拒绝加载。
 * {@code clientId} 只允许字母、数字和连字符。token 明文只留在本对象中，不得写入日志。
 */
public record ClientConfig(
        String clientId,
        String token,
        String serverHost,
        int serverPort,
        int maxOutboundSockets,
        TlsConfig tls
) {
    public static final Path DEFAULT_PATH = Path.of("fw_config/lanproxy/client.json");
    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9-]+");

    /**
     * 客户端 TLS 配置。{@code trustStorePasswordEnv} 是环境变量名，不是密码本身。
     */
    public record TlsConfig(
            String trustStore,
            String trustStorePasswordEnv,
            int connectTimeoutMillis,
            int handshakeTimeoutMillis
    ) {}

    /** 从默认路径加载配置。 */
    public static ClientConfig load() throws IOException {
        return load(DEFAULT_PATH);
    }

    /**
     * 读取并校验客户端 JSON。
     *
     * @throws IOException 文件缺失、字段非法、含映射表，或信任库文件不存在
     */
    public static ClientConfig load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Missing client config: " + path);
        }
        Map<?, ?> root = ReaderUtils.loadMap(path.toString(), StandardCharsets.UTF_8);
        String clientId = requiredString(root, "clientId");
        if (!CLIENT_ID.matcher(clientId).matches()) {
            throw new IOException("Illegal clientId: " + clientId);
        }
        String token = requiredString(root, "token");
        String serverHost = requiredString(root, "serverHost");
        int serverPort = requiredPort(root.get("serverPort"), "serverPort");
        int maxOutboundSockets = optionalPositive(root.get("maxOutboundSockets"), 128, "maxOutboundSockets");
        TlsConfig tls = loadTls(requireObject(root, "tls"));
        if (root.containsKey("mappings") || root.containsKey("dict")) {
            throw new IOException("Client config must not contain mapping tables");
        }
        if (!Files.isRegularFile(Path.of(tls.trustStore()))) {
            throw new IOException("Missing TLS trust store: " + tls.trustStore());
        }
        return new ClientConfig(clientId, token, serverHost, serverPort, maxOutboundSockets, tls);
    }

    private static TlsConfig loadTls(Map<?, ?> tls) throws IOException {
        String trustStore = requiredString(tls, "trustStore");
        String passwordEnv = requiredString(tls, "trustStorePasswordEnv");
        int connectTimeoutMillis = optionalPositive(tls.get("connectTimeoutMillis"), 5000, "connectTimeoutMillis");
        int handshakeTimeoutMillis = optionalPositive(tls.get("handshakeTimeoutMillis"), 5000, "handshakeTimeoutMillis");
        return new TlsConfig(trustStore, passwordEnv, connectTimeoutMillis, handshakeTimeoutMillis);
    }

    private static Map<?, ?> requireObject(Map<?, ?> root, String key) throws IOException {
        Object value = root.get(key);
        if (value instanceof Map<?, ?> map) return map;
        throw new IOException("Expected object field: " + key);
    }

    private static String requiredString(Map<?, ?> root, String key) throws IOException {
        Object value = root.get(key);
        if (value instanceof String text && !text.isBlank()) return text;
        throw new IOException("Expected non-blank string field: " + key);
    }

    private static int requiredPort(Object value, String key) throws IOException {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) {
                int port = (int) raw;
                if (port >= 1 && port <= 65535) return port;
            }
        }
        throw new IOException("Expected port 1-65535 in " + key);
    }

    private static int optionalPositive(Object value, int defaultValue, String key) throws IOException {
        if (value == null) return defaultValue;
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw) && raw >= 1 && raw <= Integer.MAX_VALUE) return (int) raw;
        }
        throw new IOException("Expected positive integer field: " + key);
    }
}
