package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Test;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;

import static org.junit.Assert.*;

public class ForwardingTransportTest {
    private static final String LOOPBACK = "127.0.0.1";

    @Test
    public void longLivedConnectionsThroughTwoHopsDoNotStarveNewReaders() throws Exception {
        int limit = ForwardingTransport.DEFAULT_MAX_SESSIONS;
        try (var target = new ForwardingTransport(limit, 1);
             var response = new ForwardingTransport(limit, limit);
             var request = new ForwardingTransport(limit, limit)) {
            int targetPort = listen(target, (session, writer) -> new Reader(writer)).port();
            int hubPort = listen(response, proxyTo(targetPort)).port();
            int requestPort = listen(request, proxyTo(hubPort)).port();

            List<Socket> clients = new ArrayList<>();
            try {
                for (int i = 0; i < limit; i++) {
                    Socket client = client(requestPort);
                    clients.add(client);
                    // Keep all previous clients open; the latest one still has to get its first reply.
                    assertEcho(client, i);
                }
                assertEquals(limit, request.activeSessions());
                assertEquals(limit, response.activeSessions());
                assertEquals(0, request.rejectedSessions());
                for (int i = 0; i < clients.size(); i++) assertEcho(clients.get(i), 255 - i);
            } finally {
                for (Socket client : clients) client.close();
            }
            await(() -> request.activeSessions() == 0 && response.activeSessions() == 0);
        }
    }

    @Test
    public void admissionLimitIsSharedAcrossListenersAndReleasesCapacity() throws Exception {
        try (var transport = new ForwardingTransport(1, 1)) {
            int port1 = listen(transport, (session, writer) -> new Reader(writer)).port();
            int port2 = listen(transport, (session, writer) -> new Reader(writer)).port();
            try (Socket first = client(port1)) {
                assertEcho(first, 42);
                try (Socket excess = client(port2)) {
                    assertClosedByPeer(excess);
                }
                assertEquals(1, transport.rejectedSessions());
                assertEcho(first, 43);
            }
            await(() -> transport.activeSessions() == 0);
            try (Socket next = client(port2)) {
                assertEcho(next, 44);
            }
        }
    }

    @Test
    public void outboundLimitClosesOnlyTheAffectedSessionAndRecovers() throws Exception {
        try (var target = new ForwardingTransport(2, 1);
             var proxy = new ForwardingTransport(2, 1)) {
            int targetPort = listen(target, (session, writer) -> new Reader(writer)).port();
            int proxyPort = listen(proxy, proxyTo(targetPort)).port();
            try (Socket first = client(proxyPort)) {
                assertEcho(first, 10);
                try (Socket excess = client(proxyPort)) {
                    assertClosedByPeer(excess);
                }
                assertEquals(1, proxy.rejectedOutbound());
                assertEcho(first, 11);
            }
            await(() -> proxy.activeSessions() == 0);
            try (Socket next = client(proxyPort)) {
                assertEcho(next, 12);
            }
        }
    }

    @Test
    public void connectFailureClosesTheInboundSocketAndReturnsBothPermits() throws Exception {
        int targetPort;
        try (ServerSocket unused = new ServerSocket(0)) {
            targetPort = unused.getLocalPort();
        }
        try (var proxy = new ForwardingTransport(1, 1)) {
            int proxyPort = listen(proxy, proxyTo(targetPort)).port();
            try (Socket unavailable = client(proxyPort)) {
                assertClosedByPeer(unavailable);
            }
            await(() -> proxy.activeSessions() == 0);
            try (var target = new ForwardingTransport(1, 1)) {
                target.listen(targetPort, 0, (session, writer) -> new Reader(writer), () -> {}, () -> {});
                try (Socket next = client(proxyPort)) {
                    assertEcho(next, 23);
                }
            }
        }
    }

    @Test
    public void closeWakesBothReadTasksAndStopsTheListener() throws Exception {
        try (var target = new ForwardingTransport(1, 1);
             var proxy = new ForwardingTransport(1, 1)) {
            int targetPort = listen(target, (session, writer) -> new Reader(writer)).port();
            var listener = listen(proxy, proxyTo(targetPort));
            try (Socket active = client(listener.port())) {
                assertEcho(active, 71);
                proxy.close();
                proxy.close();
                assertClosedByPeer(active);
                listener.thread().join(Duration.ofSeconds(5));
                assertFalse(listener.thread().isAlive());
                await(() -> proxy.activeSessions() == 0 && target.activeSessions() == 0);
            }
            try (var rebound = new ServerSocket(listener.port())) {
                assertTrue(rebound.isBound());
            }
        }
    }

    @Test
    public void rejectingTheInboundTaskKeepsTheListenerRunning() throws Exception {
        try (var transport = new ForwardingTransport(1, 1, rejectTask(1))) {
            int port = listen(transport, (session, writer) -> new Reader(writer)).port();
            try (Socket rejected = client(port)) {
                assertClosedByPeer(rejected);
            }
            await(() -> transport.activeSessions() == 0);
            try (Socket accepted = client(port)) {
                assertEcho(accepted, 18);
            }
        }
    }

    @Test
    public void rejectingTheOutboundTaskClosesTheConnectedSocketAndReturnsCapacity() throws Exception {
        try (var target = new ForwardingTransport(1, 1);
             var proxy = new ForwardingTransport(1, 1, rejectTask(2))) {
            int targetPort = listen(target, (session, writer) -> new Reader(writer)).port();
            int proxyPort = listen(proxy, proxyTo(targetPort)).port();
            try (Socket rejected = client(proxyPort)) {
                assertClosedByPeer(rejected);
            }
            await(() -> proxy.activeSessions() == 0 && target.activeSessions() == 0);
            try (Socket next = client(proxyPort)) {
                assertEcho(next, 19);
            }
        }
    }

    private static ThreadFactory rejectTask(int ordinal) {
        var submissions = new AtomicInteger();
        ThreadFactory virtual = Thread.ofVirtual().factory();
        return task -> submissions.incrementAndGet() == ordinal ? null : virtual.newThread(task);
    }

    private static ForwardingTransport.Listener listen(ForwardingTransport transport,
                                                        BiFunction<ForwardingTransport.Session, IWriter, IReader> factory)
            throws IOException {
        var listener = transport.listen(0, 0, factory, () -> assertFalse(Thread.currentThread().isVirtual()), () -> {});
        assertFalse(listener.thread().isVirtual());
        return listener;
    }

    private static BiFunction<ForwardingTransport.Session, IWriter, IReader> proxyTo(int port) {
        return (session, inbound) -> new Reader(inbound) {
            private IWriter target;

            @Override
            public int read(int id, byte[] bytes, int length) {
                if (target == null) {
                    try {
                        target = session.connect(LOOPBACK, port, new Reader(inbound) {
                            @Override
                            public int read(int clientId, byte[] payload, int count) {
                                inbound.write(clientId, payload, count);
                                return 0;
                            }
                        });
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                if (length > 0) target.write(id, bytes, length);
                return 0;
            }
        };
    }

    private static Socket client(int port) throws IOException {
        Socket socket = new Socket(LOOPBACK, port);
        socket.setSoTimeout(5000);
        return socket;
    }

    private static void assertEcho(Socket socket, int value) throws IOException {
        socket.getOutputStream().write(value);
        assertEquals(value, socket.getInputStream().read());
    }

    private static void assertClosedByPeer(Socket socket) throws IOException {
        try {
            assertEquals(-1, socket.getInputStream().read());
        } catch (SocketException e) {
            // Depending on the OS, immediate close is observed as EOF or as reset.
            assertTrue(e.toString(), org.wlpiaoyi.framework.utils.socket.SocketQuietErrors.isBenignClose(e));
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue("Session cleanup did not complete", condition.getAsBoolean());
    }

    private static class Reader implements IReader {
        private final IWriter writer;

        private Reader(IWriter writer) {
            assertNotNull(writer);
            this.writer = writer;
        }

        @Override
        public int begin(int clientId, String host, int port) {
            assertTrue(Thread.currentThread().isVirtual());
            return 0;
        }

        @Override
        public int read(int clientId, byte[] bytes, int length) {
            if (length > 0) writer.write(clientId, bytes, length);
            return 0;
        }

        @Override
        public void error(int clientId, Exception e) {}

        @Override
        public void end(int clientId) {}
    }
}
