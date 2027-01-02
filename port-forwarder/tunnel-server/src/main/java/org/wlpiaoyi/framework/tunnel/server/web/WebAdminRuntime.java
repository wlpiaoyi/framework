package org.wlpiaoyi.framework.tunnel.server.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens.ServerToken;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 管理端运行时。启动时读统计文件并绑定管理端口；停止时先关 HTTP，再由调用方关闭隧道后落地统计。
 */
public final class WebAdminRuntime implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WebAdminRuntime.class);
    private final TokenStore store;
    private final TokenMetrics metrics;
    private final TokenRuntime runtime;
    private final AdminHttpServer http;

    private WebAdminRuntime(TokenStore store, TokenMetrics metrics, TokenRuntime runtime, AdminHttpServer http) {
        this.store = store;
        this.metrics = metrics;
        this.runtime = runtime;
        this.http = http;
    }

    public static WebAdminRuntime start(WebManagementConfig config, ForwardingTransport transport) throws IOException {
        TokenStore store = new TokenStore(Path.of(ForwardingRequestTokens.SERVER_FILE));
        TokenMetrics metrics = new TokenMetrics(config.metricsDir(), store.lock());
        metrics.load();
        Set<String> names = new LinkedHashSet<>();
        for (ServerToken token : store.snapshot()) names.add(token.name());
        metrics.retain(names);
        TokenSessionRegistry registry = new TokenSessionRegistry();
        TokenRuntime runtime = new TokenRuntime(registry, metrics);
        HandshakeHistory handshakes = new HandshakeHistory(transport);
        ConnectionOccupancy occupancy = ConnectionOccupancy.of(transport);
        if (transport != null) transport.addHandshakeObserver(handshakes);
        AdminService service = new AdminService(store, registry, metrics, handshakes, occupancy, config.username());
        AdminSession session = new AdminSession(config.username(), config.password());
        AdminHttpServer http = new AdminHttpServer(config, service, session);
        try {
            http.start();
            logAppearance(config.appearance());
            metrics.startDailyPersist();
        } catch (IOException | RuntimeException e) {
            http.close();
            metrics.abort();
            throw e;
        }
        return new WebAdminRuntime(store, metrics, runtime, http);
    }

    public TokenRuntime runtime() {
        return runtime;
    }

    private static void logAppearance(AdminAppearance appearance) {
        logBackground("dark", appearance.dark());
        logBackground("light", appearance.light());
        log.info("[fw-res] admin-glass glassClarity={} glassBlurPx={}",
                appearance.glassClarity(), appearance.glassBlurPx());
    }

    private static void logBackground(String theme, AdminAppearance.BackgroundImage image) {
        if (image == null) {
            log.info("[fw-res] admin-background-off theme={}", theme);
            return;
        }
        if (image.present()) {
            log.info("[fw-res] admin-background-ready theme={} path={}", theme, image.configuredPath());
            return;
        }
        log.info("[fw-res] admin-background-missing theme={} path={}", theme, image.configuredPath());
    }

    public void persist() {
        metrics.persist("shutdown");
    }

    @Override
    public void close() {
        http.close();
        metrics.abort();
    }
}
