package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.TokenDigest;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理接口的业务实现。客户端和映射都按 {@code dataFile} 目录中的单份 JSON 读写，
 * 映射变更后立即热更新监听。列表和详情不返回 token 明文或 {@code tokenHash}。
 * 写操作串行执行，避免两个管理请求同时改同一份客户端文件或抢同一个对外端口。
 */
final class AdminService {
    private static final Logger log = LoggerFactory.getLogger(AdminService.class);
    private static final int NAME_MAX = 64;
    private static final int HOST_MAX = 255;
    static final int DEFAULT_PAGE_SIZE = 15;
    private static final int MAX_PAGE_SIZE = 200;

    private final ClientStore clients;
    private final ControlRegistry registry;
    private final MappingPortManager mappings;
    private final PortMetrics metrics;
    private final SecureRandom random = new SecureRandom();
    private final Object writeLock = new Object();

    AdminService(ClientStore clients, ControlRegistry registry, MappingPortManager mappings, PortMetrics metrics) {
        this.clients = clients;
        this.registry = registry;
        this.mappings = mappings;
        this.metrics = metrics;
    }

    /**
     * 扫描客户端目录，按 {@code clientId} 排序后分页返回。不含 token、摘要和映射明细。
     * 未传 {@code page}、{@code pageSize} 时分别为 1 和 15。
     */
    Map<String, Object> listClients(Map<?, ?> body) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ClientRecord record : loadAll()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("clientId", record.clientId());
            row.put("name", record.name());
            row.put("status", registry.isOnline(record.clientId()) ? 1 : 0);
            row.put("mappingCount", record.mappings().size());
            rows.add(row);
        }
        return pageResult(rows, body);
    }

    /**
     * 返回单个客户端详情。映射按对外端口排序后分页。
     * 客户端不存在时抛 {@code 40400}。
     */
    Map<String, Object> clientDetail(Map<?, ?> body) {
        ClientRecord record = requireClient(requiredClientId(body));
        List<Mapping> mappings = new ArrayList<>(record.mappings());
        mappings.sort((left, right) -> Integer.compare(left.inetPort(), right.inetPort()));
        Map<String, Object> paged = pageResult(mappingViews(mappings), body);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("clientId", record.clientId());
        data.put("name", record.name());
        data.put("status", registry.isOnline(record.clientId()) ? 1 : 0);
        data.put("mappings", paged.get("items"));
        data.put("page", paged.get("page"));
        data.put("pageSize", paged.get("pageSize"));
        data.put("total", paged.get("total"));
        return data;
    }

    /**
     * 新增客户端并生成 token。明文只放在本次返回值中，文件里只写摘要。
     */
    Map<String, Object> createClient(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        String name = requiredName(body.get("name"), "name");
        synchronized (writeLock) {
            if (findClient(clientId) != null) {
                throw AdminException.badRequest("clientId already exists");
            }
            String token = newToken();
            ClientRecord record = new ClientRecord(clientId, name, TokenDigest.sha256Hex(token), List.of());
            try {
                clients.create(record);
            } catch (IOException e) {
                throw wrapStore(e);
            }
            log.info("[lanproxy-server] client-created clientId={}", clientId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("clientId", clientId);
            data.put("name", name);
            data.put("token", token);
            return data;
        }
    }

    /** 只改显示名称，不改 {@code clientId}、token 和映射。 */
    Map<String, Object> updateClient(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        String name = requiredName(body.get("name"), "name");
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            try {
                clients.write(new ClientRecord(record.clientId(), name, record.tokenHash(), record.mappings()));
            } catch (IOException e) {
                throw wrapStore(e);
            }
            log.info("[lanproxy-server] client-updated clientId={}", clientId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("clientId", clientId);
            data.put("name", name);
            return data;
        }
    }

    /**
     * 删除客户端文件，关闭其控制连接和映射监听。删除后旧 token 立即失效。
     */
    void deleteClient(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        synchronized (writeLock) {
            requireClient(clientId);
            try {
                // 先删文件，避免客户端在连接被关掉后立刻用旧 token 重新上线。
                if (!clients.delete(clientId)) {
                    throw AdminException.notFound("client not found");
                }
            } catch (IOException e) {
                throw wrapStore(e);
            }
            registry.disconnect(clientId);
            mappings.removeClientMappings(clientId);
            log.info("[lanproxy-server] client-deleted clientId={}", clientId);
        }
    }

    /**
     * 重新发放 token。旧摘要立即被替换；若客户端在线，关闭其控制连接，迫使它用新 token 重连。
     */
    Map<String, Object> reissueToken(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            String token = newToken();
            try {
                clients.write(new ClientRecord(record.clientId(), record.name(), TokenDigest.sha256Hex(token), record.mappings()));
            } catch (IOException e) {
                throw wrapStore(e);
            }
            registry.disconnect(clientId);
            log.info("[lanproxy-server] token-reissued clientId={}", clientId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("clientId", clientId);
            data.put("token", token);
            return data;
        }
    }

    /** 给指定客户端新增映射，并立即开始监听对外端口。 */
    Map<String, Object> createMapping(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        Mapping mapping = readMapping(clientId, body, "inetPort");
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            assertPortFree(mapping.inetPort(), null);
            List<Mapping> next = new ArrayList<>(record.mappings());
            next.add(mapping);
            persist(record, next);
            try {
                mappings.addMapping(mapping);
            } catch (IOException e) {
                persist(record, record.mappings());
                throw bindFailed(mapping.inetPort(), e);
            }
            log.info("[lanproxy-server] mapping-created clientId={} inetPort={}", clientId, mapping.inetPort());
            return mappingView(mapping);
        }
    }

    /**
     * 用原来的 {@code inetPort} 定位映射。对外端口变化时停旧监听、启新监听；
     * 内网目标变化时关闭仍指向旧目标的用户连接。
     */
    Map<String, Object> updateMapping(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        int oldInetPort = requiredPort(body.get("inetPort"), "inetPort");
        int newInetPort = requiredPort(body.get("newInetPort"), "newInetPort");
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            Mapping current = findMapping(record, oldInetPort);
            Mapping updated = new Mapping(
                    clientId,
                    requiredName(body.get("name"), "name"),
                    newInetPort,
                    requiredHost(body.get("lanHost")),
                    requiredPort(body.get("lanPort"), "lanPort"),
                    current.enabled());
            if (newInetPort != oldInetPort) {
                assertPortFree(newInetPort, oldInetPort);
            }
            List<Mapping> next = new ArrayList<>();
            for (Mapping mapping : record.mappings()) {
                next.add(mapping.inetPort() == oldInetPort ? updated : mapping);
            }
            persist(record, next);
            try {
                mappings.updateMapping(oldInetPort, updated);
            } catch (IOException e) {
                persist(record, record.mappings());
                try {
                    mappings.updateMapping(updated.inetPort(), current);
                } catch (IOException ignored) {
                    mappings.removeMapping(updated.inetPort());
                    try {
                        mappings.addMapping(current);
                    } catch (IOException restoreFailed) {
                        log.error("[lanproxy-server] mapping-restore-failed clientId={} inetPort={} cause={}",
                                clientId, current.inetPort(), restoreFailed.getMessage());
                    }
                }
                throw bindFailed(newInetPort, e);
            }
            log.info("[lanproxy-server] mapping-updated clientId={} inetPort={} newInetPort={}",
                    clientId, oldInetPort, newInetPort);
            return mappingView(updated);
        }
    }

    /**
     * 启用或停用一条映射。停用后立即停止该端口监听并关闭用户连接；启用后重新监听。
     * 停用期间该 {@code inetPort} 仍被占用，避免被其它映射抢走。
     */
    Map<String, Object> setMappingEnabled(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        int inetPort = requiredPort(body.get("inetPort"), "inetPort");
        boolean enabled = requiredBoolean(body.get("enabled"), "enabled");
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            Mapping current = findMapping(record, inetPort);
            if (current.enabled() == enabled) {
                return mappingView(current);
            }
            Mapping updated = current.withEnabled(enabled);
            List<Mapping> next = new ArrayList<>();
            for (Mapping mapping : record.mappings()) {
                next.add(mapping.inetPort() == inetPort ? updated : mapping);
            }
            persist(record, next);
            try {
                mappings.setMappingEnabled(updated);
            } catch (IOException e) {
                persist(record, record.mappings());
                throw bindFailed(inetPort, e);
            }
            log.info("[lanproxy-server] mapping-{} clientId={} inetPort={}",
                    enabled ? "enabled" : "disabled", clientId, inetPort);
            return mappingView(updated);
        }
    }

    /** 删除映射，关闭该端口用户连接并停止监听。 */
    void deleteMapping(Map<?, ?> body) {
        String clientId = requiredClientId(body);
        int inetPort = requiredPort(body.get("inetPort"), "inetPort");
        synchronized (writeLock) {
            ClientRecord record = requireClient(clientId);
            findMapping(record, inetPort);
            List<Mapping> next = new ArrayList<>();
            for (Mapping mapping : record.mappings()) {
                if (mapping.inetPort() != inetPort) next.add(mapping);
            }
            persist(record, next);
            mappings.removeMapping(inetPort);
            log.info("[lanproxy-server] mapping-deleted clientId={} inetPort={}", clientId, inetPort);
        }
    }

    /**
     * 读取映射端口统计，按端口排序后分页。
     * {@code reset=true} 时先清零全部流量计数，保留当前连接数，立刻落地，再返回当前页。
     */
    Map<String, Object> metrics(Map<?, ?> body, boolean reset) {
        List<Map<String, Object>> rows = new ArrayList<>(metrics.snapshot(reset));
        rows.sort((left, right) -> Integer.compare(
                ((Number) left.get("port")).intValue(),
                ((Number) right.get("port")).intValue()));
        if (reset) {
            metrics.persist("reset");
        }
        return pageResult(rows, body);
    }

    /**
     * 按请求中的 {@code page}、{@code pageSize} 切片。页码从 1 开始；超出末页时回到最后一页。
     */
    private static Map<String, Object> pageResult(List<Map<String, Object>> rows, Map<?, ?> body) {
        int pageSize = optionalPageValue(body == null ? null : body.get("pageSize"), DEFAULT_PAGE_SIZE, "pageSize");
        if (pageSize > MAX_PAGE_SIZE) {
            throw AdminException.badRequest("pageSize must be 1-" + MAX_PAGE_SIZE);
        }
        int page = optionalPageValue(body == null ? null : body.get("page"), 1, "page");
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

    private static int optionalPageValue(Object value, int defaultValue, String key) {
        if (value == null) return defaultValue;
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) {
                int parsed = (int) raw;
                if (parsed >= 1) return parsed;
            }
        }
        throw AdminException.badRequest(key + " must be a positive integer");
    }

    private void persist(ClientRecord record, List<Mapping> next) {
        try {
            clients.write(new ClientRecord(record.clientId(), record.name(), record.tokenHash(), List.copyOf(next)));
        } catch (IOException e) {
            throw wrapStore(e);
        }
    }

    private void assertPortFree(int inetPort, Integer exceptPort) {
        for (ClientRecord record : loadAll()) {
            for (Mapping mapping : record.mappings()) {
                if (mapping.inetPort() == inetPort && (exceptPort == null || exceptPort != inetPort)) {
                    throw AdminException.badRequest("inetPort already used: " + inetPort);
                }
            }
        }
    }

    private List<ClientRecord> loadAll() {
        try {
            List<ClientRecord> records = new ArrayList<>(clients.loadAll());
            records.sort((left, right) -> left.clientId().compareTo(right.clientId()));
            return records;
        } catch (IOException e) {
            throw wrapStore(e);
        }
    }

    private ClientRecord requireClient(String clientId) {
        ClientRecord record = findClient(clientId);
        if (record == null) throw AdminException.notFound("client not found");
        return record;
    }

    private ClientRecord findClient(String clientId) {
        try {
            return clients.find(clientId).orElse(null);
        } catch (IOException e) {
            throw wrapStore(e);
        }
    }

    private static Mapping findMapping(ClientRecord record, int inetPort) {
        for (Mapping mapping : record.mappings()) {
            if (mapping.inetPort() == inetPort) return mapping;
        }
        throw AdminException.notFound("mapping not found");
    }

    private static Mapping readMapping(String clientId, Map<?, ?> body, String portKey) {
        return new Mapping(
                clientId,
                requiredName(body.get("name"), "name"),
                requiredPort(body.get(portKey), portKey),
                requiredHost(body.get("lanHost")),
                requiredPort(body.get("lanPort"), "lanPort"),
                true);
    }

    private static List<Map<String, Object>> mappingViews(List<Mapping> mappings) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Mapping mapping : mappings) {
            rows.add(mappingView(mapping));
        }
        return rows;
    }

    private static Map<String, Object> mappingView(Mapping mapping) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", mapping.name());
        row.put("inetPort", mapping.inetPort());
        row.put("lanHost", mapping.lanHost());
        row.put("lanPort", mapping.lanPort());
        row.put("enabled", mapping.enabled());
        return row;
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String requiredClientId(Map<?, ?> body) {
        Object value = body.get("clientId");
        if (!(value instanceof String text) || !ClientStore.CLIENT_ID.matcher(text).matches()) {
            throw AdminException.badRequest("illegal clientId");
        }
        return text;
    }

    private static String requiredName(Object value, String key) {
        if (value instanceof String text) {
            String name = text.trim();
            if (!name.isEmpty() && name.length() <= NAME_MAX) return name;
        }
        throw AdminException.badRequest(key + " must be 1-64 characters");
    }

    private static String requiredHost(Object value) {
        if (value instanceof String text) {
            String host = text.trim();
            if (!host.isEmpty() && host.length() <= HOST_MAX) return host;
        }
        throw AdminException.badRequest("lanHost is required");
    }

    private static boolean requiredBoolean(Object value, String key) {
        if (value instanceof Boolean flag) return flag;
        throw AdminException.badRequest(key + " must be true or false");
    }

    private static int requiredPort(Object value, String key) {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) {
                int port = (int) raw;
                if (port >= 1 && port <= 65535) return port;
            }
        }
        throw AdminException.badRequest(key + " must be 1-65535");
    }

    private static AdminException bindFailed(int inetPort, IOException e) {
        String message = e.getMessage();
        if (message != null && message.startsWith("inetPort already used")) {
            return AdminException.badRequest(message);
        }
        return AdminException.badRequest("inetPort already used: " + inetPort);
    }

    private RuntimeException wrapStore(IOException e) {
        String message = e.getMessage();
        if (message != null && message.contains("already exists")) {
            return AdminException.badRequest("clientId already exists");
        }
        log.error("[lanproxy-server] client-store-failed cause={}", message);
        return new AdminException(50000, 500, "internal error");
    }
}
