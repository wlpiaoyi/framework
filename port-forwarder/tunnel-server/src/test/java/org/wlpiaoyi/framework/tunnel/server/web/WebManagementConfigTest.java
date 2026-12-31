package org.wlpiaoyi.framework.tunnel.server.web;

import org.junit.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class WebManagementConfigTest {
    @Test
    public void missingOrDisabledSectionDoesNotStartAdmin() throws Exception {
        assertFalse(WebManagementConfig.from(Map.of("bindAddress", "127.0.0.1", "port", 30010), 30010).enabled());
        Map<String, Object> root = base();
        root.put("web-management", Map.of("enabled", false));
        assertFalse(WebManagementConfig.from(root, 30010).enabled());
    }

    @Test
    public void enabledSectionRequiresPortUsernameAndPassword() throws Exception {
        WebManagementConfig config = WebManagementConfig.from(enabled("admin", "admin", 30011), 30010);
        assertTrue(config.enabled());
        assertEquals("127.0.0.1", config.bindAddress());
        assertEquals(30011, config.port());
        assertEquals("fw_config/tunnel/token-metrics", config.metricsDir().toString().replace('\\', '/'));
    }

    @Test
    public void rejectsTunnelPortAndAbsoluteMetricsDir() {
        assertThrows(IOException.class, () -> WebManagementConfig.from(enabled("admin", "admin", 30010), 30010));
        Map<String, Object> root = enabled("admin", "admin", 30011);
        @SuppressWarnings("unchecked")
        Map<String, Object> section = (Map<String, Object>) root.get("web-management");
        section.put("metricsDir", "C:/tmp/metrics");
        assertThrows(IOException.class, () -> WebManagementConfig.from(root, 30010));
    }

    @Test
    public void missingBackgroundFallsBackAndEscapedPathIsRejected() throws Exception {
        Map<String, Object> missing = enabled("admin", "admin", 30011);
        missing.put("background-img-light", "target/missing-admin-bg.jpg");
        WebManagementConfig config = WebManagementConfig.from(missing, 30010);
        assertFalse(config.appearance().hasLightBackground());
        assertEquals("target/missing-admin-bg.jpg", config.appearance().light().configuredPath());

        Map<String, Object> escaped = enabled("admin", "admin", 30011);
        escaped.put("background-img-dark", "../outside.jpg");
        assertThrows(IOException.class, () -> WebManagementConfig.from(escaped, 30010));
    }

    private static Map<String, Object> base() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("bindAddress", "127.0.0.1");
        root.put("port", 30010);
        return root;
    }

    private static Map<String, Object> enabled(String username, String password, int port) {
        Map<String, Object> root = base();
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("enabled", true);
        section.put("port", port);
        section.put("username", username);
        section.put("password", password);
        root.put("web-management", section);
        return root;
    }
}
