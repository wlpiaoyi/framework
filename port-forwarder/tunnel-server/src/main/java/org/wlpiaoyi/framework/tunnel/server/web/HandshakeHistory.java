package org.wlpiaoyi.framework.tunnel.server.web;

import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;

import java.util.ArrayList;
import java.util.List;

/**
 * 进程内握手历史。只保留最近一批记录，重启后清空。
 * 扫描可能在短时间内产生大量失败握手，因此用固定容量环形缓冲，避免历史无限增长。
 */
final class HandshakeHistory implements ForwardingTransport.HandshakeObserver {
    static final int CAPACITY = 500;

    private final ForwardingTransport transport;
    private final Object lock = new Object();
    private final HandshakeRecord[] records = new HandshakeRecord[CAPACITY];
    private int next;
    private int size;
    private long sequence;

    HandshakeHistory(ForwardingTransport transport) {
        this.transport = transport;
    }

    static HandshakeHistory disabled() {
        return new HandshakeHistory(null);
    }

    @Override
    public void handshakeFinished(ForwardingTransport.HandshakeEvent event) {
        ConnectionOccupancy occupancy = ConnectionOccupancy.of(transport);
        HandshakeRecord record;
        synchronized (lock) {
            record = new HandshakeRecord(++sequence, event, occupancy.snapshot());
            records[next] = record;
            next = (next + 1) % CAPACITY;
            if (size < CAPACITY) size++;
        }
    }

    List<HandshakeRecord> snapshot() {
        synchronized (lock) {
            List<HandshakeRecord> rows = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                int index = (next - 1 - i + CAPACITY) % CAPACITY;
                rows.add(records[index]);
            }
            return rows;
        }
    }

    record HandshakeRecord(long id, ForwardingTransport.HandshakeEvent event, ConnectionOccupancy.Snapshot occupancy) {
    }
}
