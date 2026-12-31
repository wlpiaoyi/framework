package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.utils.data.ReaderUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * {@code proxy-server} 启动配置，对应 {@code fw_config/lanproxy/server.json}。
 * 相对路径以进程工作目录为基准。本对象不保存密钥库密码，密码只通过环境变量名引用。
 */
public record ServerConfig(
        String bindAddress,
        int port,
        String dataFile,
        String metricsFile,
        int maxConcurrentSessions,
        int timeOut,
        AdminConfig admin,
        TlsConfig tls,
        AppearanceConfig appearance
) {
    public static final Path DEFAULT_PATH = Path.of("fw_config/lanproxy/server.json");
    /** 未配置 {@code glass-clarity} 时沿用当前管理台约 28px 的毛玻璃模糊。 */
    public static final int DEFAULT_GLASS_CLARITY = 42;
    static final long MAX_BACKGROUND_BYTES = 16L * 1024 * 1024;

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

    /**
     * 一张可选背景图。路径写了但文件不存在时 {@code file} 为空，该主题回退云母底。
     */
    public record BackgroundImage(
            String configuredPath,
            Path file,
            String contentType
    ) {
        public boolean present() {
            return file != null;
        }
    }

    /**
     * 管理台外观。深色、浅色各用一张背景图，仅在对应路径配置且文件存在时启用。
     * {@code glassClarity} 为 0–100，数值越大毛玻璃越清晰、模糊越小。
     */
    public record AppearanceConfig(
            BackgroundImage dark,
            BackgroundImage light,
            int glassClarity
    ) {
        public boolean hasDarkBackground() {
            return dark != null && dark.present();
        }

        public boolean hasLightBackground() {
            return light != null && light.present();
        }

        public boolean hasBackground() {
            return hasDarkBackground() || hasLightBackground();
        }

        /** 把清晰度映射成 CSS 模糊像素。42 对应现有默认 28px。 */
        public int glassBlurPx() {
            return Math.round((100 - glassClarity) * 28f / 58f);
        }

        public int backdropBlurPx() {
            return Math.round(glassBlurPx() * 18f / 28f);
        }
    }

    /** 从默认路径加载配置。 */
    public static ServerConfig load() throws IOException {
        return load(DEFAULT_PATH);
    }

    /**
     * 读取并校验服务器 JSON。
     *
     * @throws IOException 文件缺失、字段非法、{@code dataFile} 不是目录、{@code metricsFile} 路径非法，或密钥库文件不存在
     */
    public static ServerConfig load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Missing server config: " + path);
        }
        Map<?, ?> root = ReaderUtils.loadMap(path.toString(), StandardCharsets.UTF_8);
        String bindAddress = requiredString(root, "bindAddress");
        int port = requiredPort(root.get("port"), "port");
        String dataFile = requiredString(root, "dataFile");
        String metricsFile = requiredString(root, "metricsFile");
        int maxConcurrentSessions = optionalPositive(root.get("maxConcurrentSessions"), 128, "maxConcurrentSessions");
        int timeOut = optionalPositive(root.get("timeOut"), 60, "timeOut");
        AdminConfig admin = loadAdmin(requireObject(root, "admin"));
        TlsConfig tls = loadTls(requireObject(root, "tls"));
        AppearanceConfig appearance = loadAppearance(root);
        Path dataDir = Path.of(dataFile);
        if (!Files.isDirectory(dataDir)) {
            throw new IOException("dataFile must be an existing directory: " + dataFile);
        }
        Path metricsPath = resolveInsideWorkingDirectory(metricsFile, "metricsFile");
        boolean legacyFilePath = Files.isRegularFile(metricsPath)
                || metricsPath.getFileName().toString().endsWith(".json");
        if (legacyFilePath) {
            // 兼容上一版把 metricsFile 配成单个汇总文件的部署，落地目录取该文件所在目录。
            Path metricsParent = metricsPath.getParent();
            if (metricsParent == null) {
                throw new IOException("metricsFile must stay inside the process working directory: " + metricsFile);
            }
            Files.createDirectories(metricsParent);
        } else {
            Files.createDirectories(metricsPath);
            if (!Files.isDirectory(metricsPath)) {
                throw new IOException("metricsFile must be a directory: " + metricsFile);
            }
        }
        if (!Files.isRegularFile(Path.of(tls.keyStore()))) {
            throw new IOException("Missing TLS key store: " + tls.keyStore());
        }
        return new ServerConfig(bindAddress, port, dataFile, metricsFile, maxConcurrentSessions, timeOut, admin, tls, appearance);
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

    /**
     * 读取深浅色背景图和毛玻璃清晰度。某一主题的路径写了但文件不存在时，该主题回退云母底，不阻止启动。
     */
    private static AppearanceConfig loadAppearance(Map<?, ?> root) throws IOException {
        int glassClarity = optionalRange(root.get("glass-clarity"), DEFAULT_GLASS_CLARITY, 0, 100, "glass-clarity");
        return new AppearanceConfig(
                loadBackground(root, "background-img-dark"),
                loadBackground(root, "background-img-light"),
                glassClarity
        );
    }

    private static BackgroundImage loadBackground(Map<?, ?> root, String key) throws IOException {
        String configured = optionalString(root, key);
        if (configured == null) return null;
        Path resolved = resolveInsideWorkingDirectory(configured, key);
        if (!Files.isRegularFile(resolved)) {
            return new BackgroundImage(configured, null, null);
        }
        String contentType = imageContentType(resolved);
        if (contentType == null) {
            throw new IOException(key + " must be a jpg, jpeg, png, webp, or gif file: " + configured);
        }
        long size = Files.size(resolved);
        if (size < 1 || size > MAX_BACKGROUND_BYTES) {
            throw new IOException(key + " must be between 1 byte and 16 MiB: " + configured);
        }
        return new BackgroundImage(configured, resolved, contentType);
    }

    /**
     * 把配置路径限制在进程工作目录内，避免未登录请求读到目录外的文件。
     */
    static Path resolveInsideWorkingDirectory(String configured, String key) throws IOException {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path candidate = Path.of(configured);
        Path resolved = (candidate.isAbsolute() ? candidate : cwd.resolve(candidate)).toAbsolutePath().normalize();
        if (!isInside(cwd, resolved)) {
            throw new IOException(key + " must stay inside the process working directory: " + configured);
        }
        return resolved;
    }

    static boolean isInside(Path root, Path child) {
        Path base = root.toAbsolutePath().normalize();
        Path target = child.toAbsolutePath().normalize();
        if (target.startsWith(base)) return true;
        String baseText = base.toString();
        String targetText = target.toString();
        if (targetText.length() < baseText.length()) return false;
        if (!targetText.regionMatches(true, 0, baseText, 0, baseText.length())) return false;
        if (targetText.length() == baseText.length()) return true;
        char next = targetText.charAt(baseText.length());
        return next == '/' || next == '\\';
    }

    static String imageContentType(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".gif")) return "image/gif";
        return null;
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

    private static String optionalString(Map<?, ?> root, String key) throws IOException {
        Object value = root.get(key);
        if (value == null) return null;
        if (value instanceof String text) return text.isBlank() ? null : text;
        throw new IOException("Expected string field: " + key);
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

    private static int optionalRange(Object value, int defaultValue, int min, int max, String key) throws IOException {
        if (value == null) return defaultValue;
        int number = requiredInt(value, key);
        if (number < min || number > max) {
            throw new IOException("Expected integer " + min + "-" + max + " in " + key);
        }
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
