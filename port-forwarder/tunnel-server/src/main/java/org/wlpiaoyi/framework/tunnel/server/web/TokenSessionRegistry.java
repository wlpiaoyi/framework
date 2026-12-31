package org.wlpiaoyi.framework.tunnel.server.web;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 已通过令牌校验、且尚未关闭的隧道会话。停用、删除、重新发放时按名称关闭。
 */
final class TokenSessionRegistry {
    private final Map<Integer, LiveSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, NameStatus> statuses = new ConcurrentHashMap<>();
    private final Unmatched unmatched = new Unmatched();

    void rememberPeer(int clientId, String peer) {
        LiveSession session = sessions.get(clientId);
        if (session != null) session.peer = peer;
    }

    void accept(int clientId, String name, String peer, Runnable closer) {
        long now = System.currentTimeMillis();
        sessions.compute(clientId, (id, current) -> {
            if (current != null) return current;
            return new LiveSession(clientId, name, peer, now, closer);
        });
        status(name).lastAcceptedAt = now;
    }

    void rejectNamed(String name, String reason, String peer) {
        NameStatus status = status(name);
        status.lastRejectedAt = System.currentTimeMillis();
        status.lastRejectReason = reason;
        status.lastRejectPeer = peer;
    }

    void rejectUnmatched(String reason, String peer) {
        unmatched.count.incrementAndGet();
        unmatched.lastRejectedAt = System.currentTimeMillis();
        unmatched.lastRejectReason = reason;
        unmatched.lastRejectPeer = peer;
    }

    void setTarget(int clientId, String target) {
        LiveSession session = sessions.get(clientId);
        if (session != null) session.target = target;
    }

    void clearTarget(int clientId) {
        LiveSession session = sessions.get(clientId);
        if (session != null) session.target = null;
    }

    void addUp(int clientId, long bytes) {
        LiveSession session = sessions.get(clientId);
        if (session != null && bytes > 0) session.upBytes.addAndGet(bytes);
    }

    void addDown(int clientId, long bytes) {
        LiveSession session = sessions.get(clientId);
        if (session != null && bytes > 0) session.downBytes.addAndGet(bytes);
    }

    String nameOf(int clientId) {
        LiveSession session = sessions.get(clientId);
        return session == null ? null : session.name;
    }

    void unregister(int clientId) {
        sessions.remove(clientId);
    }

    int connections(String name) {
        int count = 0;
        for (LiveSession session : sessions.values()) {
            if (session.name.equals(name)) count++;
        }
        return count;
    }

    void rename(String oldName, String newName) {
        for (LiveSession session : sessions.values()) {
            if (session.name.equals(oldName)) session.name = newName;
        }
        NameStatus status = statuses.remove(oldName);
        if (status != null) statuses.put(newName, status);
    }

    void closeName(String name) {
        List<LiveSession> closing = new ArrayList<>();
        for (LiveSession session : sessions.values()) {
            if (session.name.equals(name)) closing.add(session);
        }
        for (LiveSession session : closing) {
            session.closer.run();
        }
    }

    List<LiveSession> sessions(String name) {
        List<LiveSession> rows = new ArrayList<>();
        for (LiveSession session : sessions.values()) {
            if (session.name.equals(name)) rows.add(session);
        }
        rows.sort(Comparator.comparingLong(item -> item.startedAt));
        return rows;
    }

    NameStatus status(String name) {
        return statuses.computeIfAbsent(name, key -> new NameStatus());
    }

    void removeStatus(String name) {
        statuses.remove(name);
    }

    Unmatched unmatched() {
        return unmatched;
    }

    static final class LiveSession {
        final int clientId;
        volatile String name;
        volatile String peer;
        final long startedAt;
        final Runnable closer;
        volatile String target;
        final AtomicLong upBytes = new AtomicLong();
        final AtomicLong downBytes = new AtomicLong();

        LiveSession(int clientId, String name, String peer, long startedAt, Runnable closer) {
            this.clientId = clientId;
            this.name = name;
            this.peer = peer;
            this.startedAt = startedAt;
            this.closer = closer;
        }
    }

    static final class NameStatus {
        volatile Long lastAcceptedAt;
        volatile Long lastRejectedAt;
        volatile String lastRejectReason;
        volatile String lastRejectPeer;
    }

    static final class Unmatched {
        final AtomicLong count = new AtomicLong();
        volatile Long lastRejectedAt;
        volatile String lastRejectReason;
        volatile String lastRejectPeer;
    }
}
