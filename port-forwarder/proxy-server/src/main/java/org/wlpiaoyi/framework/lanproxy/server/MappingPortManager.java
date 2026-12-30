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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 按客户端 JSON 中的映射监听 {@code inetPort}，并为每条用户连接建立独立会话。
 * 同一映射端口可同时处理多条用户连接；每条会话有自己的 {@code sessionId} 和数据连接。
 * 进程启动时读取全部客户端映射；某个客户端离线时仍保持它的端口监听，但立即关闭新的用户连接。
 * 一个客户端的控制连接断开时，只关闭该客户端当前全部用户会话，其他客户端的映射和会话继续工作。
 */
final class MappingPortManager implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(MappingPortManager.class);

    private final ServerConfig config;
    private final ControlRegistry registry;
    private final Map<Integer, Mapping> mappings = new ConcurrentHashMap<>();
    private final Map<String, UserSession> sessions = new ConcurrentHashMap<>();
    private final List<ServerSocket> listeners = new ArrayList<>();
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean closed;

    MappingPortManager(ServerConfig config, ControlRegistry registry) {
        this.config = config;
        this.registry = registry;
    }

    /**
     * 根据已加载的客户端记录启动映射监听。
     *
     * @throws IOException 映射端口重复或绑定失败
     */
    void start(List<ClientRecord> clients) throws IOException {
        for (ClientRecord client : clients) {
            for (Mapping mapping : client.mappings()) {
                Mapping previous = mappings.putIfAbsent(mapping.inetPort(), mapping);
                if (previous != null) {
                    throw new IOException("Duplicate inetPort " + mapping.inetPort()
                            + " for clientId=" + previous.clientId() + " and clientId=" + mapping.clientId());
                }
                bind(mapping);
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

    private void bind(Mapping mapping) throws IOException {
        ServerSocket listener = new ServerSocket();
        listener.bind(new InetSocketAddress(config.bindAddress(), mapping.inetPort()));
        listeners.add(listener);
        Thread.ofPlatform().name("lanproxy-mapping-" + mapping.inetPort()).start(() -> acceptLoop(listener, mapping));
        log.info("[lanproxy-server] mapping-listen inetPort={} clientId={} lanHost={} lanPort={}",
                mapping.inetPort(), mapping.clientId(), mapping.lanHost(), mapping.lanPort());
    }

    private void acceptLoop(ServerSocket listener, Mapping mapping) {
        try {
            while (!closed && !listener.isClosed()) {
                Socket user = listener.accept();
                io.execute(() -> handleUser(user, mapping));
            }
        } catch (IOException e) {
            if (!closed) {
                log.error("[lanproxy-server] mapping-accept-failed inetPort={} cause={}",
                        mapping.inetPort(), e.getClass().getSimpleName(), e);
            }
        } finally {
            log.info("[lanproxy-server] mapping-listen-stopped inetPort={} clientId={}",
                    mapping.inetPort(), mapping.clientId());
        }
    }

    /**
     * 处理一条用户连接。客户端离线、配对超时或下发失败时关闭该连接，服务器进程继续运行。
     */
    private void handleUser(Socket user, Mapping mapping) {
        String peer = String.valueOf(user.getRemoteSocketAddress());
        ControlSession control = registry.get(mapping.clientId());
        if (control == null) {
            log.info("[lanproxy-server] user-rejected inetPort={} peer={} reason=client-offline",
                    mapping.inetPort(), peer);
            closeQuietly(user);
            return;
        }
        String sessionId = UUID.randomUUID().toString();
        UserSession session = new UserSession(sessionId, mapping.clientId(), mapping.inetPort(), user);
        sessions.put(sessionId, session);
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
            // 配对完成后才读用户连接；同一端口上的其他会话继续各自转发。
            session.pumpUserToData();
        } catch (Exception e) {
            log.info("[lanproxy-server] session-failed sessionId={} clientId={} inetPort={} cause={}",
                    sessionId, mapping.clientId(), mapping.inetPort(), e.getClass().getSimpleName());
            session.close("session-failed");
        } finally {
            sessions.remove(sessionId, session);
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
        for (ServerSocket listener : listeners) {
            try {
                listener.close();
            } catch (IOException ignored) {
            }
        }
        for (UserSession session : sessions.values()) {
            session.close("server-stop");
        }
        sessions.clear();
        io.shutdownNow();
    }
}
