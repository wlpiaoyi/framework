package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * {@code proxy-server} 启动配置，对应 {@code fw_config/lanproxy/server.json}。
 * 相对路径以进程工作目录为基准。本对象不保存密钥库密码，密码只通过环境变量名引用。
 */
public record ServerConfig(
        String bindAddress,
        int port,
        String dataFile,
        int maxConcurrentSessions,
        int timeOut,
        AdminConfig admin,
        TlsConfig tls
) {
    public static final Path DEFAULT_PATH = Path.of("fw_config/lanproxy/server.json");

    /**
     * 管理 HTTP 配置。{@code passwordEnv} 是环境变量名，不是密码本身。
     */
    public record AdminConfig(
            String bindAddress,
            int port,
            String username,
            String passwordEnv
    ) {}

    /**
     * 服务器 TLS 配置。{@code keyStorePasswordEnv} 是环境变量名，不是密码本身。
     */
    public record TlsConfig(
            String keyStore,
            String keyStorePasswordEnv,
            int handshakeTimeoutMillis
    ) {}

    /** 从默认路径加载配置。 */
    public static ServerConfig load() throws IOException {
        return load(DEFAULT_PATH);
    }

    /**
     * 读取并校验服务器 JSON。
     *
     * @throws IOException 文件缺失、字段非法、{@code dataFile} 不是目录，或密钥库文件不存在
     */
    public static ServerConfig load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Missing server config: " + path);
        }
        Map<?, ?> root = ReaderUtils.loadMap(path.toString(), StandardCharsets.UTF_8);
        String bindAddress = requiredString(root, "bindAddress");
        int port = requiredPort(root.get("port"), "port");
        String dataFile = requiredString(root, "dataFile");
        int maxConcurrentSessions = optionalPositive(root.get("maxConcurrentSessions"), 128, "maxConcurrentSessions");
        int timeOut = optionalPositive(root.get("timeOut"), 60, "timeOut");
        AdminConfig admin = loadAdmin(requireObject(root, "admin"));
        TlsConfig tls = loadTls(requireObject(root, "tls"));
        Path dataDir = Path.of(dataFile);
        if (!Files.isDirectory(dataDir)) {
            throw new IOException("dataFile must be an existing directory: " + dataFile);
        }
        if (!Files.isRegularFile(Path.of(tls.keyStore()))) {
            throw new IOException("Missing TLS key store: " + tls.keyStore());
        }
        return new ServerConfig(bindAddress, port, dataFile, maxConcurrentSessions, timeOut, admin, tls);
    }

    private static AdminConfig loadAdmin(Map<?, ?> admin) throws IOException {
        String bindAddress = requiredString(admin, "bindAddress");
        int port = requiredPort(admin.get("port"), "admin.port");
        String username = requiredString(admin, "username");
        String passwordEnv = requiredString(admin, "passwordEnv");
        String password = System.getenv(passwordEnv);
        if (password == null || password.isEmpty()) {
            throw new IOException("Missing password environment variable: " + passwordEnv);
        }
        return new AdminConfig(bindAddress, port, username, passwordEnv);
    }

    private static TlsConfig loadTls(Map<?, ?> tls) throws IOException {
        String keyStore = requiredString(tls, "keyStore");
        String passwordEnv = requiredString(tls, "keyStorePasswordEnv");
        int handshakeTimeoutMillis = optionalPositive(tls.get("handshakeTimeoutMillis"), 5000, "handshakeTimeoutMillis");
        return new TlsConfig(keyStore, passwordEnv, handshakeTimeoutMillis);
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
        int port = requiredInt(value, key);
        if (port < 1 || port > 65535) throw new IOException("Expected port 1-65535 in " + key);
        return port;
    }

    private static int optionalPositive(Object value, int defaultValue, String key) throws IOException {
        if (value == null) return defaultValue;
        int number = requiredInt(value, key);
        if (number < 1) throw new IOException("Expected positive integer field: " + key);
        return number;
    }

    private static int requiredInt(Object value, String key) throws IOException {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) return (int) raw;
        }
        throw new IOException("Expected integer field: " + key);
    }
}
