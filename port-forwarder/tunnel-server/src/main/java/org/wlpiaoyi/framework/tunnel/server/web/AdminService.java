package org.wlpiaoyi.framework.tunnel.server.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens.ServerToken;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理接口业务。列表和详情不返回完整令牌；新建和重新发放只在当次响应里给出十进制字符串。
 */
final class AdminService {
    private static final Logger log = LoggerFactory.getLogger(AdminService.class);
    static final int DEFAULT_PAGE_SIZE = 15;
    private static final int MAX_PAGE_SIZE = 200;

    private final TokenStore store;
    private final TokenSessionRegistry registry;
    private final TokenMetrics metrics;
    private final HandshakeHistory handshakes;
    private final ConnectionOccupancy occupancy;
    private final String adminUsername;

    AdminService(TokenStore store, TokenSessionRegistry registry, TokenMetrics metrics, String adminUsername) {
        this(store, registry, metrics, HandshakeHistory.disabled(), ConnectionOccupancy.unavailable(), adminUsername);
    }

    AdminService(TokenStore store, TokenSessionRegistry registry, TokenMetrics metrics,
                 HandshakeHistory handshakes, ConnectionOccupancy occupancy, String adminUsername) {
        this.store = store;
        this.registry = registry;
        this.metrics = metrics;
        this.handshakes = handshakes;
        this.occupancy = occupancy;
        this.adminUsername = adminUsername;
    }

    Map<String, Object> listTokens(JsonObject body) {
        String keyword = optionalKeyword(body);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ServerToken token : store.snapshot()) {
            if (keyword != null && !token.name().contains(keyword)) continue;
            rows.add(tokenView(token));
        }
        rows.sort(Comparator.comparing(row -> (String) row.get("name")));
        return pageResult(rows, body);
    }

    Map<String, Object> tokenDetail(JsonObject body) {
        ServerToken token = store.require(requiredName(body, "name"));
        Map<String, Object> data = tokenView(token);
        TokenSessionRegistry.NameStatus status = registry.status(token.name());
        data.put("lastAcceptedAt", status.lastAcceptedAt);
        data.put("lastRejectedAt", status.lastRejectedAt);
        data.put("lastRejectReason", status.lastRejectReason);
        data.put("lastRejectPeer", status.lastRejectPeer);
        return data;
    }

    Map<String, Object> createToken(JsonObject body) {
        String name = requiredName(body, "name");
        boolean enabled = optionalBoolean(body, "enabled", true);
        Long token = optionalToken(body);
        ServerToken created = mutate(() -> store.create(name, enabled, token));
        metrics.ensure(created.name());
        log.info("[fw-res] admin-token-create username={} name={}", adminUsername, created.name());
        return issued(created);
    }

    void updateToken(JsonObject body) {
        String name = requiredName(body, "name");
        String newName = requiredName(body, "newName");
        mutate(() -> {
            store.rename(name, newName);
            return null;
        });
        registry.rename(name, newName);
        metrics.rename(name, newName);
        log.info("[fw-res] admin-token-rename username={} name={} newName={}", adminUsername, name, newName);
    }

    void setEnabled(JsonObject body) {
        String name = requiredName(body, "name");
        boolean enabled = requiredBoolean(body, "enabled");
        mutate(() -> store.setEnabled(name, enabled));
        if (!enabled) registry.closeName(name);
        log.info("[fw-res] admin-token-set-enabled username={} name={} enabled={}", adminUsername, name, enabled);
    }

    Map<String, Object> reissueToken(JsonObject body) {
        String name = requiredName(body, "name");
        Long token = optionalToken(body);
        ServerToken updated = mutate(() -> store.reissue(name, token));
        registry.closeName(name);
        log.info("[fw-res] admin-token-reissue username={} name={}", adminUsername, name);
        return issued(updated);
    }

    void deleteToken(JsonObject body) {
        String name = requiredName(body, "name");
        mutate(() -> store.delete(name));
        registry.closeName(name);
        registry.removeStatus(name);
        metrics.remove(name);
        log.info("[fw-res] admin-token-delete username={} name={}", adminUsername, name);
    }

    Map<String, Object> sessions(JsonObject body) {
        String name = requiredName(body, "name");
        store.require(name);
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (TokenSessionRegistry.LiveSession session : registry.sessions(name)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sessionId", session.clientId);
            row.put("peer", session.peer);
            row.put("startedAt", session.startedAt);
            row.put("durationMs", Math.max(0, now - session.startedAt));
            row.put("target", session.target);
            row.put("upBytes", session.upBytes.get());
            row.put("downBytes", session.downBytes.get());
            rows.add(row);
        }
        return pageResult(rows, body);
    }

    Map<String, Object> unmatched() {
        TokenSessionRegistry.Unmatched unmatched = registry.unmatched();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", unmatched.count.get());
        data.put("lastRejectedAt", unmatched.lastRejectedAt);
        data.put("lastRejectReason", unmatched.lastRejectReason);
        data.put("lastRejectPeer", unmatched.lastRejectPeer);
        return data;
    }

    Map<String, Object> metrics(JsonObject body) {
        String keyword = optionalKeyword(body);
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ServerToken token : store.snapshot()) {
            if (keyword != null && !token.name().contains(keyword)) continue;
            rows.add(metricView(token, now));
        }
        rows.sort(Comparator.comparing(row -> (String) row.get("name")));
        Map<String, Object> data = pageResult(rows, body);
        data.put("occupancy", occupancy.snapshot().view());
        return data;
    }

    Map<String, Object> handshakes(JsonObject body) {
        String keyword = optionalKeyword(body);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (HandshakeHistory.HandshakeRecord record : handshakes.snapshot()) {
            if (keyword != null && !matchesHandshake(record, keyword)) continue;
            rows.add(handshakeView(record));
        }
        Map<String, Object> data = pageResult(rows, body);
        data.put("occupancy", occupancy.snapshot().view());
        return data;
    }

    Map<String, Object> resetMetrics(JsonObject body) {
        String name = requiredName(body, "name");
        ServerToken token = store.require(name);
        try {
            metrics.reset(name);
        } catch (IOException e) {
            log.error("[fw-res] admin-metrics-reset-failed username={} name={} cause={}",
                    adminUsername, name, e.getMessage());
            throw AdminException.serverError("internal error");
        }
        log.info("[fw-res] admin-metrics-reset username={} name={}", adminUsername, name);
        return metricView(token, System.currentTimeMillis());
    }

    private static boolean matchesHandshake(HandshakeHistory.HandshakeRecord record, String keyword) {
        var event = record.event();
        return contains(event.peer(), keyword) || contains(event.outcome(), keyword)
                || String.valueOf(event.clientId()).contains(keyword);
    }

    private static boolean contains(String value, String keyword) {
        return value != null && value.contains(keyword);
    }

    private static Map<String, Object> handshakeView(HandshakeHistory.HandshakeRecord record) {
        var event = record.event();
        var occupancy = record.occupancy();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", record.id());
        row.put("clientId", event.clientId());
        row.put("peer", event.peer());
        row.put("listenPort", event.listenPort());
        row.put("startedAt", event.startedAt());
        row.put("finishedAt", event.finishedAt());
        row.put("durationMs", Math.max(0, event.finishedAt() - event.startedAt()));
        row.put("outcome", event.outcome());
        row.put("handshakeUsed", occupancy.handshakeUsed());
        row.put("handshakeLimit", occupancy.handshakeLimit());
        row.put("sessionUsed", occupancy.sessionUsed());
        row.put("sessionLimit", occupancy.sessionLimit());
        return row;
    }

    private Map<String, Object> tokenView(ServerToken token) {
        int connections = registry.connections(token.name());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", token.name());
        row.put("enabled", token.enabled());
        row.put("online", connections > 0);
        row.put("connections", connections);
        row.put("upBytes", metrics.upBytes(token.name()));
        row.put("downBytes", metrics.downBytes(token.name()));
        row.put("tokenMask", TokenStore.mask(token.token()));
        return row;
    }

    private Map<String, Object> metricView(ServerToken token, long now) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", token.name());
        row.put("enabled", token.enabled());
        row.put("connections", registry.connections(token.name()));
        row.put("upBytes", metrics.upBytes(token.name()));
        row.put("downBytes", metrics.downBytes(token.name()));
        row.put("timestamp", now);
        return row;
    }

    private static Map<String, Object> issued(ServerToken token) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", token.name());
        data.put("enabled", token.enabled());
        data.put("token", Long.toString(token.token()));
        return data;
    }

    private <T> T mutate(StoreAction<T> action) {
        synchronized (store.lock()) {
            try {
                return action.run();
            } catch (AdminException e) {
                throw e;
            } catch (IOException e) {
                log.error("[fw-res] admin-token-write-failed username={} cause={}", adminUsername, e.getMessage());
                throw AdminException.serverError("internal error");
            }
        }
    }

    private static Map<String, Object> pageResult(List<Map<String, Object>> rows, JsonObject body) {
        int pageSize = optionalPageValue(body, "pageSize", DEFAULT_PAGE_SIZE);
        if (pageSize > MAX_PAGE_SIZE) throw AdminException.badRequest("pageSize must be 1-" + MAX_PAGE_SIZE);
        int page = optionalPageValue(body, "page", 1);
        int total = rows.size();
        int pages = Math.max(1, (total + pageSize - 1) / pageSize);
        if (page > pages) page = pages;
        int from = Math.min((page - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page", page);
        data.put("pageSize", pageSize);
        data.put("total", total);
        data.put("items", List.copyOf(rows.subList(from, to)));
        return data;
    }

    private static int optionalPageValue(JsonObject body, String key, int defaultValue) {
        if (body == null || !body.has(key) || body.get(key).isJsonNull()) return defaultValue;
        JsonElement value = body.get(key);
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                int parsed = new BigDecimal(value.getAsString()).intValueExact();
                if (parsed >= 1) return parsed;
            } catch (ArithmeticException | NumberFormatException ignored) {
            }
        }
        throw AdminException.badRequest(key + " must be a positive integer");
    }

    private static String optionalKeyword(JsonObject body) {
        if (body == null || !body.has("keyword") || body.get("keyword").isJsonNull()) return null;
        if (!body.get("keyword").isJsonPrimitive() || !body.get("keyword").getAsJsonPrimitive().isString()) {
            throw AdminException.badRequest("keyword must be a string");
        }
        String keyword = body.get("keyword").getAsString().trim();
        return keyword.isEmpty() ? null : keyword;
    }

    private static String requiredName(JsonObject body, String key) {
        if (body == null || !body.has(key) || !body.get(key).isJsonPrimitive()
                || !body.get(key).getAsJsonPrimitive().isString()) {
            throw AdminException.badRequest(key + " must be 1-64 characters");
        }
        String name = body.get(key).getAsString().trim();
        if (name.isEmpty() || name.length() > 64) {
            throw AdminException.badRequest(key + " must be 1-64 characters");
        }
        return name;
    }

    private static boolean requiredBoolean(JsonObject body, String key) {
        if (body != null && body.has(key) && body.get(key).isJsonPrimitive()
                && body.get(key).getAsJsonPrimitive().isBoolean()) {
            return body.get(key).getAsBoolean();
        }
        throw AdminException.badRequest(key + " must be true or false");
    }

    private static boolean optionalBoolean(JsonObject body, String key, boolean defaultValue) {
        if (body == null || !body.has(key) || body.get(key).isJsonNull()) return defaultValue;
        return requiredBoolean(body, key);
    }

    private static Long optionalToken(JsonObject body) {
        if (body == null || !body.has("token") || body.get("token").isJsonNull()) return null;
        JsonElement value = body.get("token");
        if (!value.isJsonPrimitive()) throw AdminException.badRequest("token must be a long integer");
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (!primitive.isNumber() && !primitive.isString()) {
            throw AdminException.badRequest("token must be a long integer");
        }
        try {
            return new BigDecimal(primitive.getAsString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw AdminException.badRequest("token must be a long integer");
        }
    }

    @FunctionalInterface
    private interface StoreAction<T> {
        T run() throws IOException;
    }
}
