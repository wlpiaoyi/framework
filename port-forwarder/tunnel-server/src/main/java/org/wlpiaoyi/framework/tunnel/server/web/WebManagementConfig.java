package org.wlpiaoyi.framework.tunnel.server.web;

import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * 读取 {@code response.json} 的 {@code web-management}。未配置或 {@code enabled=false} 时不启动管理端。
 */
public record WebManagementConfig(
        boolean enabled,
        String bindAddress,
        int port,
        String username,
        String password,
        Path metricsDir,
        AdminAppearance appearance
) {
    static final String DEFAULT_METRICS_DIR = "fw_config/tunnel/token-metrics";

    public static WebManagementConfig fromProcessConfig() throws IOException {
        return from(ForwardUtils.getCONFIG_MAP(), ForwardUtils.getResponseListenPort());
    }

    static WebManagementConfig from(Map<?, ?> root, int tunnelPort) throws IOException {
        Object raw = root.get("web-management");
        if (raw == null) return disabled();
        if (!(raw instanceof Map<?, ?> section)) {
            throw new IOException("Expected a web-management object in fw_config/tunnel/response.json");
        }
        if (!section.containsKey("enabled")) {
            throw new IOException("Expected a boolean web-management.enabled");
        }
        if (!(section.get("enabled") instanceof Boolean enabled)) {
            throw new IOException("Expected a boolean web-management.enabled");
        }
        if (!enabled) return disabled();

        String bindAddress = requiredBindAddress(root);
        int port = requiredPort(section.get("port"));
        if (port == tunnelPort) {
            throw new IOException("web-management.port must differ from tunnel port");
        }
        String username = requiredText(section.get("username"), "web-management.username", 64);
        String password = requiredText(section.get("password"), "web-management.password", 256);
        Path metricsDir = metricsDir(section.get("metricsDir"));
        return new WebManagementConfig(true, bindAddress, port, username, password, metricsDir, AdminAppearance.from(root));
    }

    private static WebManagementConfig disabled() {
        return new WebManagementConfig(false, null, 0, null, null, Path.of(DEFAULT_METRICS_DIR), AdminAppearance.none());
    }

    private static String requiredBindAddress(Map<?, ?> root) throws IOException {
        if (!(root.get("bindAddress") instanceof String host) || host.isBlank()) {
            throw new IOException("Expected an explicit bindAddress in fw_config/tunnel/response.json");
        }
        return host;
    }

    private static int requiredPort(Object value) throws IOException {
        if (value instanceof Number number) {
            double parsed = number.doubleValue();
            if (parsed >= 1 && parsed <= 65535 && parsed == Math.rint(parsed)) return (int) parsed;
        }
        throw new IOException("Expected web-management.port to be an integer from 1 to 65535");
    }

    private static String requiredText(Object value, String field, int max) throws IOException {
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (!trimmed.isEmpty() && trimmed.length() <= max) return trimmed;
        }
        throw new IOException("Expected a non-empty " + field);
    }

    private static Path metricsDir(Object value) throws IOException {
        String text = value == null ? DEFAULT_METRICS_DIR : requiredText(value, "web-management.metricsDir", 512);
        Path path = Path.of(text).normalize();
        if (path.isAbsolute()) {
            throw new IOException("web-management.metricsDir must be a relative path");
        }
        Path root = Path.of("").toAbsolutePath().normalize();
        Path resolved = root.resolve(path).normalize();
        if (!resolved.startsWith(root)) {
            throw new IOException("web-management.metricsDir must stay inside the working directory");
        }
        return path;
    }
}
