package org.wlpiaoyi.framework.tunnel.server.web;

import org.junit.Test;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;

import static org.junit.Assert.assertEquals;

public class HandshakeHistoryTest {
    @Test
    public void keepsNewestRecordsWithinCapacity() {
        HandshakeHistory history = HandshakeHistory.disabled();
        for (int i = 1; i <= HandshakeHistory.CAPACITY + 3; i++) {
            history.handshakeFinished(new ForwardingTransport.HandshakeEvent(
                    30010, i, "127.0.0.1:" + i, i, i + 1, ForwardingTransport.HANDSHAKE_ACCEPTED));
        }
        var rows = history.snapshot();
        assertEquals(HandshakeHistory.CAPACITY, rows.size());
        assertEquals(HandshakeHistory.CAPACITY + 3, rows.get(0).event().clientId());
        assertEquals(4, rows.get(rows.size() - 1).event().clientId());
    }
}
