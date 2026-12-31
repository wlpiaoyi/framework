package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.lanproxy.protocol.ConnectTarget;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessage;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyMessageType;
import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 按客户端 JSON 中的映射监听 {@code inetPort}，并为每条用户连接建立独立会话。
 * 同一映射端口可同时处理多条用户连接；每条会话有自己的 {@code sessionId} 和数据连接。
 * 管理接口增删改映射后立即热更新监听。停用的映射保留端口占用，但不监听、不转发。
 * 某个客户端离线时仍保持它的已启用端口监听，但立即关闭新的用户连接。
 * 一个客户端的控制连接断开时，只关闭该客户端当前全部用户会话。
 */
final class MappingPortManager implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(MappingPortManager.class);

    private final ServerConfig config;
    private final ControlRegistry registry;
    private final PortMetrics metrics;
    private final SessionQuota quota;
    private final Map<Integer, Mapping> mappings = new ConcurrentHashMap<>();
    private final Map<String, UserSession> sessions = new ConcurrentHashMap<>();
    private final Map<Integer, ServerSocket> listeners = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean closed;

    MappingPortManager(ServerConfig config, ControlRegistry registry, PortMetrics metrics, SessionQuota quota) {
        this.config = config;
        this.registry = registry;
        this.metrics = metrics;
        this.quota = quota;
    }

    /**
     * 根据已加载的客户端记录启动映射监听。
     *
     * @throws IOException 映射端口重复或绑定失败
     */
    void start(List<ClientRecord> clients) throws IOException {
        for (ClientRecord client : clients) {
            for (Mapping mapping : client.mappings()) {
                addMapping(mapping);
            }
        }
    }

    /**
     * 新增一条映射并立即开始监听。
     *
     * @throws IOException 端口已被占用或绑定失败
     */
    synchronized void addMapping(Mapping mapping) throws IOException {
        Mapping previous = mappings.putIfAbsent(mapping.inetPort(), mapping);
        if (previous != null) {
            throw new IOException("inetPort already used: " + mapping.inetPort());
        }
        if (!mapping.enabled()) {
            // 停用只停监听，统计继续挂在这个端口上，重新启用后接着累计。
            metrics.bind(mapping.inetPort(), mapping.clientId());
            log.info("[lanproxy-server] mapping-disabled inetPort={} clientId={} reason=loaded-disabled",
                    mapping.inetPort(), mapping.clientId());
            return;
        }
        try {
            bind(mapping);
        } catch (IOException e) {
            mappings.remove(mapping.inetPort(), mapping);
            throw e;
        }
    }

    /**
     * 替换一条已有映射。对外端口变化时先停旧监听再绑新端口；内网目标变化时关闭该端口上的旧会话。
     *
     * @throws IOException 新端口冲突或绑定失败
     */
    synchronized void updateMapping(int oldInetPort, Mapping mapping) throws IOException {
        Mapping current = mappings.get(oldInetPort);
        if (current == null || !current.clientId().equals(mapping.clientId())) {
            throw new IOException("mapping not found");
        }
        boolean portChanged = mapping.inetPort() != oldInetPort;
        boolean targetChanged = !current.lanHost().equals(mapping.lanHost()) || current.lanPort() != mapping.lanPort();
        if (portChanged && mappings.containsKey(mapping.inetPort())) {
            throw new IOException("inetPort already used: " + mapping.inetPort());
        }
        // 内网目标或对外端口变化时，旧用户连接必须关掉，避免继续打到旧目标。
        if (portChanged || targetChanged) {
            closePortSessions(oldInetPort, "mapping-updated");
        }
        if (portChanged) {
            if (current.enabled()) unbind(oldInetPort);
            metrics.unbind(oldInetPort);
            mappings.remove(oldInetPort);
            addMapping(mapping);
            return;
        }
        mappings.put(oldInetPort, mapping);
        metrics.bind(mapping.inetPort(), mapping.clientId());
        log.info("[lanproxy-server] mapping-updated inetPort={} clientId={} lanHost={} lanPort={} enabled={}",
                mapping.inetPort(), mapping.clientId(), mapping.lanHost(), mapping.lanPort(), mapping.enabled());
    }

    /**
     * 启用或停用一条已有映射。停用后关闭该端口用户连接并停止监听；启用后立即重新监听。
     *
     * @throws IOException 重新绑定失败
     */
    synchronized void setMappingEnabled(Mapping mapping) throws IOException {
        Mapping current = mappings.get(mapping.inetPort());
        if (current == null || !current.clientId().equals(mapping.clientId())) {
            throw new IOException("mapping not found");
        }
        if (current.enabled() == mapping.enabled()) {
            mappings.put(mapping.inetPort(), mapping);
            return;
        }
        if (mapping.enabled()) {
            mappings.put(mapping.inetPort(), mapping);
            try {
                bind(mapping);
            } catch (IOException e) {
                mappings.put(mapping.inetPort(), current);
                throw e;
            }
            log.info("[lanproxy-server] mapping-enabled inetPort={} clientId={}",
                    mapping.inetPort(), mapping.clientId());
            return;
        }
        closePortSessions(mapping.inetPort(), "mapping-disabled");
        // 停用只停监听、关连接，统计计数留着给管理台继续看。
        unbind(mapping.inetPort());
        mappings.put(mapping.inetPort(), mapping);
        log.info("[lanproxy-server] mapping-disabled inetPort={} clientId={}",
                mapping.inetPort(), mapping.clientId());
    }

    /** 删除映射：关闭该端口用户连接并停止监听，同时丢掉该端口统计。 */
    synchronized void removeMapping(int inetPort) {
        Mapping mapping = mappings.remove(inetPort);
        if (mapping == null) return;
        closePortSessions(inetPort, "mapping-deleted");
        if (mapping.enabled()) unbind(inetPort);
        metrics.unbind(inetPort);
    }

    /** 删除客户端时停止其全部映射端口。 */
    synchronized void removeClientMappings(String clientId) {
        for (Mapping mapping : List.copyOf(mappings.values())) {
            if (clientId.equals(mapping.clientId())) {
                removeMapping(mapping.inetPort());
            }
        }
    }

    UserSession find(String sessionId) {
        return sessions.get(sessionId);
    }

    /**
     * 数据连接认证通过后，把 socket 绑到等待中的用户会话。
     *
     * @return 配对成功返回会话；会话不存在、客户端不匹配或已经配对时返回 {@code null}
     */
    UserSession pair(String sessionId, String clientId, javax.net.ssl.SSLSocket dataSocket) {
        UserSession session = sessions.get(sessionId);
        if (session == null || !clientId.equals(session.clientId()) || session.isClosed()) {
            return null;
        }
        if (!session.attachData(dataSocket)) {
            return null;
        }
        session.startKeepAlive(ProxyProtocol.SERVER_WRITE_IDLE_SECONDS, config.timeOut());
        log.info("[lanproxy-server] session-paired sessionId={} clientId={} inetPort={}",
                sessionId, clientId, session.inetPort());
        return session;
    }

    /** 客户端控制连接断开时，关闭该客户端当前全部用户会话。映射端口继续监听。 */
    void closeClientSessions(String clientId) {
        for (UserSession session : sessions.values()) {
            if (clientId.equals(session.clientId())) {
                session.close("client-offline");
                sessions.remove(session.sessionId(), session);
            }
        }
    }

    void remove(UserSession session) {
        sessions.remove(session.sessionId(), session);
    }

    private void closePortSessions(int inetPort, String reason) {
        for (UserSession session : sessions.values()) {
            if (session.inetPort() == inetPort) {
                session.close(reason);
                sessions.remove(session.sessionId(), session);
            }
        }
    }

    private void bind(Mapping mapping) throws IOException {
        ServerSocket listener = new ServerSocket();
        listener.bind(new InetSocketAddress(config.bindAddress(), mapping.inetPort()));
        listeners.put(mapping.inetPort(), listener);
        metrics.bind(mapping.inetPort(), mapping.clientId());
        int inetPort = mapping.inetPort();
        Thread.ofPlatform().name("lanproxy-mapping-" + inetPort).start(() -> acceptLoop(listener, inetPort));
        log.info("[lanproxy-server] mapping-listen inetPort={} clientId={} lanHost={} lanPort={}",
                mapping.inetPort(), mapping.clientId(), mapping.lanHost(), mapping.lanPort());
    }

    /** 停止该端口监听。统计是否丢掉由调用方决定：停用保留，删除才清。 */
    private void unbind(int inetPort) {
        ServerSocket listener = listeners.remove(inetPort);
        if (listener != null) {
            try {
                listener.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void acceptLoop(ServerSocket listener, int inetPort) {
        try {
            while (!closed && !listener.isClosed()) {
                Socket user = listener.accept();
                if (!quota.tryAcquire()) {
                    log.warn("[lanproxy-server] quota-exceeded kind=user-accept inetPort={} peer={} used={} max={} rejected={}",
                            inetPort, user.getRemoteSocketAddress(), quota.used(), quota.max(), quota.rejected());
                    closeQuietly(user);
                    continue;
                }
                try {
                    io.execute(() -> {
                        try {
                            handleUser(user, inetPort);
                        } finally {
                            quota.release();
                        }
                    });
                } catch (RuntimeException e) {
                    quota.release();
                    closeQuietly(user);
                    throw e;
                }
            }
        } catch (IOException e) {
            if (!closed && !listener.isClosed()) {
                log.error("[lanproxy-server] mapping-accept-failed inetPort={} cause={}",
                        inetPort, e.getClass().getSimpleName(), e);
            }
        } finally {
            Mapping mapping = mappings.get(inetPort);
            String clientId = mapping == null ? "-" : mapping.clientId();
            log.info("[lanproxy-server] mapping-listen-stopped inetPort={} clientId={}", inetPort, clientId);
        }
    }

    /**
     * 处理一条用户连接。每次都读取当前映射，保证热更新后的内网目标立即生效。
     * 客户端离线、配对超时或下发失败时关闭该连接，服务器进程继续运行。
     */
    private void handleUser(Socket user, int inetPort) {
        Mapping mapping = mappings.get(inetPort);
        String peer = String.valueOf(user.getRemoteSocketAddress());
        if (mapping == null || !mapping.enabled()) {
            closeQuietly(user);
            return;
        }
        ControlSession control = registry.get(mapping.clientId());
        if (control == null) {
            log.info("[lanproxy-server] user-rejected inetPort={} peer={} reason=client-offline",
                    mapping.inetPort(), peer);
            closeQuietly(user);
            return;
        }
        String sessionId = UUID.randomUUID().toString();
        UserSession session = new UserSession(sessionId, mapping.clientId(), mapping.inetPort(), user, metrics);
        sessions.put(sessionId, session);
        metrics.channelOpen(mapping.inetPort(), mapping.clientId());
        log.info("[lanproxy-server] session-open sessionId={} clientId={} inetPort={} peer={}",
                sessionId, mapping.clientId(), mapping.inetPort(), peer);
        try {
            // 配对前不读用户连接；CONNECT 只携带这一次需要的内网目标。
            control.send(new ProxyMessage(
                    ProxyMessageType.CONNECT,
                    control.nextSerial(),
                    sessionId,
                    new ConnectTarget(mapping.lanHost(), mapping.lanPort()).encode()));
            if (!session.awaitPaired()) {
                session.close("pair-timeout");
                return;
            }
            session.pumpUserToData();
        } catch (Exception e) {
            log.info("[lanproxy-server] session-failed sessionId={} clientId={} inetPort={} cause={}",
                    sessionId, mapping.clientId(), mapping.inetPort(), e.getClass().getSimpleName());
            session.close("session-failed");
        } finally {
            sessions.remove(sessionId, session);
            metrics.channelClose(mapping.inetPort());
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        closed = true;
        for (Integer inetPort : List.copyOf(listeners.keySet())) {
            unbind(inetPort);
        }
        for (UserSession session : sessions.values()) {
            session.close("server-stop");
        }
        sessions.clear();
        io.shutdownNow();
    }
}
