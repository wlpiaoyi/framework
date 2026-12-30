package org.wlpiaoyi.framework.lanproxy.server;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 记录当前在线的控制连接。不同 {@code clientId} 可以同时在线；同一 {@code clientId} 只保留先登记成功的那条。
 * 登记和注销可被多条接入虚拟线程并发调用。
 */
final class ControlRegistry {
    private final ConcurrentHashMap<String, ControlSession> online = new ConcurrentHashMap<>();

    /**
     * 尝试登记。
     *
     * @return 该 {@code clientId} 原先不在线时返回 {@code true}；已在线则返回 {@code false}，已有连接保持不变
     */
    boolean tryRegister(String clientId, ControlSession session) {
        return online.putIfAbsent(clientId, session) == null;
    }

    /**
     * 仅当登记的仍是这条会话时才移除，避免后到的失败连接误删先上线的会话。
     */
    void unregister(String clientId, ControlSession session) {
        online.remove(clientId, session);
    }

    /** @return 当前在线的控制连接；离线时返回 {@code null} */
    ControlSession get(String clientId) {
        return online.get(clientId);
    }

    /** @return 该 {@code clientId} 当前是否已有在线控制连接 */
    boolean isOnline(String clientId) {
        return online.containsKey(clientId);
    }

    /**
     * 管理接口删除客户端或重发 token 时，关闭该客户端当前控制连接。
     * 接入读循环随后会注销在线状态并清理用户会话。
     */
    void disconnect(String clientId) {
        ControlSession session = online.get(clientId);
        if (session != null) {
            session.close();
        }
    }
}
