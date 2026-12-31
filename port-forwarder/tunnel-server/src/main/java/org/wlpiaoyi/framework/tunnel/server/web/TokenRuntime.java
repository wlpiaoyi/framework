package org.wlpiaoyi.framework.tunnel.server.web;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 转发路径上的管理端挂钩。未启用管理端时使用空实现，读循环保持原有行为。
 */
public final class TokenRuntime {
    public static final TokenRuntime DISABLED = new TokenRuntime(null, null);

    private final TokenSessionRegistry registry;
    private final TokenMetrics metrics;
    private final ConcurrentHashMap<Integer, String> peers = new ConcurrentHashMap<>();

    TokenRuntime(TokenSessionRegistry registry, TokenMetrics metrics) {
        this.registry = registry;
        this.metrics = metrics;
    }

    boolean enabled() {
        return registry != null;
    }

    public void begin(int clientId, String peer) {
        if (!enabled()) return;
        peers.put(clientId, peer);
    }

    String peer(int clientId) {
        return peers.getOrDefault(clientId, "-");
    }

    public void accept(int clientId, String name, Runnable closer) {
        if (!enabled()) return;
        registry.accept(clientId, name, peer(clientId), closer);
    }

    public void reject(int clientId, String name, String reason) {
        if (!enabled()) return;
        String peer = peer(clientId);
        if ("disabled".equals(reason) || "changed".equals(reason)) {
            if (name != null) registry.rejectNamed(name, reason, peer);
            else registry.rejectUnmatched(reason, peer);
        } else {
            registry.rejectUnmatched(reason, peer);
        }
    }

    public void setTarget(int clientId, String target) {
        if (enabled()) registry.setTarget(clientId, target);
    }

    public void addUp(int clientId, String name, int bytes) {
        if (!enabled() || bytes <= 0) return;
        registry.addUp(clientId, bytes);
        metrics.addUp(name, bytes);
    }

    public void addDown(int clientId, int bytes) {
        if (!enabled() || bytes <= 0) return;
        String name = registry.nameOf(clientId);
        registry.addDown(clientId, bytes);
        metrics.addDown(name, bytes);
    }

    public void end(int clientId) {
        if (!enabled()) return;
        registry.unregister(clientId);
        peers.remove(clientId);
    }
}
