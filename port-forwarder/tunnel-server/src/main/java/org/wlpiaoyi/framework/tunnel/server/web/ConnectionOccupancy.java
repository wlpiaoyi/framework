package org.wlpiaoyi.framework.tunnel.server.web;

import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 读取隧道传输层当前的握手名额和转发名额占用。
 * 管理端未接入传输层时返回空占用，便于单独测试 HTTP。
 */
final class ConnectionOccupancy {
    private final ForwardingTransport transport;

    private ConnectionOccupancy(ForwardingTransport transport) {
        this.transport = transport;
    }

    static ConnectionOccupancy of(ForwardingTransport transport) {
        return new ConnectionOccupancy(transport);
    }

    static ConnectionOccupancy unavailable() {
        return new ConnectionOccupancy(null);
    }

    Snapshot snapshot() {
        if (transport == null) {
            return new Snapshot(0, 0, 0, 0, 0, 0, System.currentTimeMillis());
        }
        return new Snapshot(
                transport.pendingHandshakes(),
                transport.maxPendingHandshakes(),
                transport.forwardingSessions(),
                transport.maxConcurrentSessions(),
                transport.rejectedHandshakes(),
                transport.rejectedSessions(),
                System.currentTimeMillis());
    }

    record Snapshot(int handshakeUsed, int handshakeLimit, int sessionUsed, int sessionLimit,
                    long rejectedHandshakes, long rejectedSessions, long timestamp) {
        Map<String, Object> view() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("handshakeUsed", handshakeUsed);
            row.put("handshakeLimit", handshakeLimit);
            row.put("sessionUsed", sessionUsed);
            row.put("sessionLimit", sessionLimit);
            row.put("rejectedHandshakes", rejectedHandshakes);
            row.put("rejectedSessions", rejectedSessions);
            row.put("timestamp", timestamp);
            return row;
        }
    }
}
