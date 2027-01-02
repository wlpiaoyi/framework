package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.BufferCaches;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.RequestMessage;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.ResponseMessage;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_REQUEST;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_RESPONSE;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol.TLS_V2;

public class ForwardingTlsTest {
    @ClassRule public static final TemporaryFolder STORES = new TemporaryFolder();
    private static final String LOOPBACK = "127.0.0.1";
    private static final String PASSWORD = "test-only-password";
    private static final Set<String> TLS_13_AEAD_SUITES = Set.of(
            "TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
            "TLS_AES_128_CCM_SHA256", "TLS_AES_128_CCM_8_SHA256");

    @BeforeClass
    public static void generateCertificates() throws Exception {
        identity("hub", "serverAuth", "SAN=dns:localhost");
        identity("request", "clientAuth");
        identity("untrusted", "clientAuth");
        trust("trusted-request", "request");
        trust("trusted-hub", "hub");
        trust("wrong-trust", "untrusted");
    }

    @Test
    public void v2NegotiatesTls13AeadAndCarriesCompleteFrames() throws Exception {
        var received = new AtomicReference<RequestMessage>();
        byte[] upload = new byte[ForwardUtils.BUFF_CACHE_SIZE * 2 + 17];
        byte[] download = new byte[ForwardUtils.BUFF_CACHE_SIZE + 9];
        var random = new Random(41);
        random.nextBytes(upload);
        random.nextBytes(download);

        try (var hub = new ForwardingTransport(1, 1);
             var socket = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 5000, TLS_V2), (session, writer) -> new Reader(writer) {
                        private final BufferCaches frame = new BufferCaches();

                        @Override public int read(int id, byte[] bytes, int len) {
                            if (frame.loadIfNeed(bytes, 0, len) < 0) return 0;
                            var request = new RequestMessage(0);
                            request.formatBytes(frame.getBuffers(), 0, frame.getFrameLength());
                            received.set(request);
                            var response = new ResponseMessage(request.getId());
                            response.setData(download);
                            byte[] encoded = new byte[ForwardUtils.MAX_CACHE_SIZE];
                            writer.write(id, encoded, response.toBytes(encoded, 0));
                            frame.reset();
                            return 0;
                        }
                    }, () -> {}, () -> {}).port();

            socket.setSoTimeout(5000);
            socket.connect(new InetSocketAddress("localhost", port), 5000);
            socket.startHandshake();
            var negotiated = socket.getSession();
            assertEquals("TLSv1.3", negotiated.getProtocol());
            assertEquals("port-forwarder/2", socket.getApplicationProtocol());
            assertTrue(negotiated.getCipherSuite(), TLS_13_AEAD_SUITES.contains(negotiated.getCipherSuite()));

            var request = new RequestMessage(41);
            request.setToken(1234567890L);
            request.setHost(LOOPBACK);
            request.setPort(8080);
            request.setData(upload);
            byte[] encoded = new byte[ForwardUtils.MAX_CACHE_SIZE];
            int requestLength = request.toBytes(encoded, 0);
            socket.getOutputStream().write(encoded, 0, requestLength);

            var expected = new ResponseMessage(request.getId());
            expected.setData(download);
            int responseLength = expected.toBytes(encoded, 0);
            byte[] reply = socket.getInputStream().readNBytes(responseLength);
            assertEquals(responseLength, reply.length);
            var response = new ResponseMessage(0);
            assertEquals(responseLength, response.formatBytes(reply, 0, reply.length));
            assertEquals(request.getId(), response.getId());
            assertArrayEquals(download, response.getData());

            var delivered = received.get();
            assertNotNull(delivered);
            assertEquals(requestLength, delivered.getLen());
            assertEquals(request.getId(), delivered.getId());
            assertEquals(request.getToken(), delivered.getToken());
            assertEquals(request.getHost(), delivered.getHost());
            assertEquals(request.getPort(), delivered.getPort());
            assertArrayEquals(upload, delivered.getData());
        }
    }

    @Test
    public void v2HubRejectsTls12BeforeCreatingReader() throws Exception {
        var readers = new AtomicInteger();
        try (var hub = new ForwardingTransport(1, 1);
             var socket = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 5000, TLS_V2),
                    (session, writer) -> { readers.incrementAndGet(); return new Reader(writer); }, () -> {}, () -> {}).port();
            socket.setEnabledProtocols(new String[]{"TLSv1.2"});
            socket.setSoTimeout(5000);
            socket.connect(new InetSocketAddress("localhost", port), 5000);
            assertThrows(SSLHandshakeException.class, socket::startHandshake);
            await(() -> hub.activeSessions() == 0);
            assertEquals(0, readers.get());
        }
    }

    @Test
    public void onlyAuthenticatedHubTrafficCanReachTheTarget() throws Exception {
        var readers = new AtomicInteger();
        var targetConnections = new AtomicInteger();
        try (var target = new ForwardingTransport(1, 1);
             var hub = new ForwardingTransport(1, 1);
             var request = new ForwardingTransport(1, 1)) {
            int targetPort = target.listen(0, 0, (session, writer) -> new Reader(writer) {
                @Override public int begin(int id, String host, int port) {
                    targetConnections.incrementAndGet();
                    return 1;
                }
            }, () -> {}, () -> {}).port();
            int hubPort = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 1500, TLS_V2),
                    (session, writer) -> {
                        readers.incrementAndGet();
                        return proxy(session, writer, LOOPBACK, targetPort, null);
                    }, () -> {}, () -> {}).port();

            var noCertificate = SSLContext.getInstance("TLSv1.3");
            var trustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            try (var input = Files.newInputStream(store("trusted-hub"))) {
                var store = KeyStore.getInstance("PKCS12");
                store.load(input, PASSWORD.toCharArray());
                trustManager.init(store);
            }
            noCertificate.init(null, trustManager.getTrustManagers(), null);
            try (var socket = (SSLSocket) noCertificate.getSocketFactory().createSocket()) {
                var parameters = socket.getSSLParameters();
                parameters.setApplicationProtocols(new String[]{TLS_V2.alpn});
                socket.setSSLParameters(parameters);
                assertRejected(socket, hubPort);
            }
            await(() -> hub.activeSessions() == 0);
            try (var socket = tls(TUNNEL_REQUEST, "untrusted", "trusted-hub", 3000, TLS_V2).newClientSocket()) {
                assertRejected(socket, hubPort);
            }
            await(() -> hub.activeSessions() == 0);
            try (var plain = localClient(hubPort)) {
                plain.getOutputStream().write("not a TLS connection".getBytes(StandardCharsets.US_ASCII));
                assertTlsListenerClosed(plain);
            }
            await(() -> hub.activeSessions() == 0);
            try (var idle = localClient(hubPort)) {
                await(() -> hub.activeSessions() == 1);
                assertTlsListenerClosed(idle);
            }
            await(() -> hub.activeSessions() == 0);
            assertEquals(0, readers.get());
            assertEquals(0, targetConnections.get());

            var requestTls = tls(TUNNEL_REQUEST, "request", "trusted-hub", 3000, TLS_V2);
            int requestPort = request.listen(0, 0, (session, writer) -> proxy(session, writer, "localhost", hubPort, requestTls),
                    () -> {}, () -> {}).port();
            try (var client = localClient(requestPort)) {
                for (int value : new int[]{18, 123, 221}) {
                    client.getOutputStream().write(value);
                    assertEquals(value, client.getInputStream().read());
                }
                assertEquals(1, readers.get());
                assertEquals(1, targetConnections.get());
            }
            await(() -> hub.activeSessions() == 0 && request.activeSessions() == 0);
        }
    }

    @Test
    public void v2HubRejectsMissingAndWrongAlpnBeforeCreatingReader() throws Exception {
        var readers = new AtomicInteger();
        try (var hub = new ForwardingTransport(1, 1)) {
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 3000, TLS_V2),
                    (session, writer) -> { readers.incrementAndGet(); return new Reader(writer); }, () -> {}, () -> {}).port();
            var legacy = tls(TUNNEL_REQUEST, "request", "trusted-hub", 3000);
            try (var socket = legacy.newClientSocket()) {
                assertRejected(socket, port);
            }
            await(() -> hub.activeSessions() == 0);
            try (var socket = legacy.newClientSocket()) {
                var parameters = socket.getSSLParameters();
                parameters.setApplicationProtocols(new String[]{"port-forwarder/99"});
                socket.setSSLParameters(parameters);
                assertRejected(socket, port);
            }
            await(() -> hub.activeSessions() == 0);
            assertEquals(0, readers.get());
        }
    }

    @Test
    public void v2RequestDoesNotSendApplicationBytesToLegacyHub() throws Exception {
        var legacyReads = new AtomicInteger();
        try (var hub = new ForwardingTransport(1, 1);
             var request = new ForwardingTransport(1, 1)) {
            int hubPort = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 3000),
                    (session, writer) -> new Reader(writer) {
                        @Override public int read(int id, byte[] bytes, int len) {
                            legacyReads.incrementAndGet();
                            return super.read(id, bytes, len);
                        }
                    }, () -> {}, () -> {}).port();
            var requestTls = tls(TUNNEL_REQUEST, "request", "trusted-hub", 3000, TLS_V2);
            int port = request.listen(0, 0, (session, writer) -> proxy(session, writer, "localhost", hubPort, requestTls),
                    () -> {}, () -> {}).port();
            try (var client = localClient(port)) {
                client.getOutputStream().write(37);
                assertClosed(client);
            }
            await(() -> request.activeSessions() == 0 && hub.activeSessions() == 0);
            assertEquals(0, legacyReads.get());
        }
    }

    @Test
    public void v2RequiresTlsAndUnknownWireProtocolIsRejected() {
        for (var side : ForwardUtils.ConfigSide.values()) {
            for (var protocol : List.of("tls-v2", "tls-v3", true)) {
                var failure = assertThrows(IOException.class, () -> ForwardingTls.fromConfig(
                        Map.of("wireProtocol", protocol, "tls", Map.of("enabled", false)), side,
                        name -> { throw new AssertionError("Should reject before loading credentials"); }));
                assertTrue(failure.getMessage().contains("wireProtocol"));
            }
        }
    }

    @Test
    public void rejectsWrongHubAddressAndUntrustedHubBeforeForwarding() throws Exception {
        var readers = new AtomicInteger();
        try (var hub = new ForwardingTransport(1, 1);
             var request = new ForwardingTransport(1, 1)) {
            int hubPort = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 3000),
                    (session, writer) -> { readers.incrementAndGet(); return new Reader(writer); }, () -> {}, () -> {}).port();
            var trusted = tls(TUNNEL_REQUEST, "request", "trusted-hub", 3000);
            var wrongTrust = tls(TUNNEL_REQUEST, "request", "wrong-trust", 3000);
            for (int port : new int[]{
                    request.listen(0, 0, (s, writer) -> proxy(s, writer, LOOPBACK, hubPort, trusted), () -> {}, () -> {}).port(),
                    request.listen(0, 0, (s, writer) -> proxy(s, writer, "localhost", hubPort, wrongTrust), () -> {}, () -> {}).port()}) {
                try (var client = localClient(port)) {
                    assertClosed(client);
                }
                await(() -> request.activeSessions() == 0 && hub.activeSessions() == 0);
            }
            assertEquals(0, readers.get());
        }
    }

    @Test
    public void outboundHandshakeTimeoutClosesAndReleasesSession() throws Exception {
        try (var silentHub = new ServerSocket(0, 10, InetAddress.getByName(LOOPBACK));
             var request = new ForwardingTransport(1, 1)) {
            silentHub.setSoTimeout(5000);
            var credentials = tls(TUNNEL_REQUEST, "request", "trusted-hub", 500);
            int port = request.listen(0, 0,
                    (session, writer) -> proxy(session, writer, "localhost", silentHub.getLocalPort(), credentials),
                    () -> {}, () -> {}).port();
            try (var client = localClient(port); var ignored = silentHub.accept()) {
                assertClosed(client);
            }
            await(() -> request.activeSessions() == 0);
        }
    }

    @Test
    public void missingCredentialsOrInvalidTimeoutsFailClosed() throws Exception {
        assertThrows(IOException.class, () -> ForwardingTls.fromConfig(Map.of(), TUNNEL_RESPONSE, name -> PASSWORD));
        assertThrows(IOException.class, () -> ForwardingTls.fromConfig(
                Map.of("tls", Map.of("enabled", true)), TUNNEL_RESPONSE, name -> PASSWORD));
        var settings = Map.of("keyStore", store("request").toString(), "trustStore", store("trusted-hub").toString(),
                "keyStorePasswordEnv", "KEY_PASSWORD", "trustStorePasswordEnv", "TRUST_PASSWORD");
        assertThrows(IOException.class, () -> ForwardingTls.fromConfig(Map.of("tls", settings), TUNNEL_REQUEST, name -> null));
        assertThrows(IOException.class, () -> ForwardingTls.fromConfig(Map.of("tls", settings), TUNNEL_REQUEST, name -> "wrong"));
        assertThrows(IOException.class, () -> tls(TUNNEL_RESPONSE, "hub", "request", 1000));
        assertThrows(IOException.class, () -> tls(TUNNEL_RESPONSE, "trusted-hub", "trusted-request", 1000));
        assertThrows(IOException.class, () -> tls(TUNNEL_REQUEST, "request", "trusted-hub", 0));
    }

    @Test
    public void onlyExplicitBooleanFalseDisablesTlsAndSkipsCredentialLoading() throws Exception {
        for (var side : ForwardUtils.ConfigSide.values()) {
            var disabled = ForwardingTls.fromConfig(Map.of("tls", Map.of("enabled", false)), side,
                    name -> { throw new AssertionError("TLS is disabled: password lookup should not occur"); });
            assertTrue(disabled.isEmpty());
            assertThrows(IOException.class, () -> ForwardingTls.fromConfig(
                    Map.of("tls", Map.of("enabled", "false")), side, name -> PASSWORD));
        }
    }

    @Test
    public void pendingHandshakeLimitDoesNotConsumeForwardingSlots() throws Exception {
        try (var hub = new ForwardingTransport(2, 2, 1);
             var trusted = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 4000, TLS_V2),
                    (session, writer) -> new Reader(writer), () -> {}, () -> {}).port();

            trusted.setSoTimeout(5000);
            trusted.connect(new InetSocketAddress("localhost", port), 5000);
            trusted.startHandshake();
            await(() -> hub.forwardingSessions() == 1 && hub.pendingHandshakes() == 0);

            try (var holder = localClient(port)) {
                await(() -> hub.pendingHandshakes() == 1);
                try (var excess = localClient(port)) {
                    assertTlsListenerClosed(excess);
                }
                assertEquals(1, hub.rejectedHandshakes());
                assertEquals(1, hub.forwardingSessions());
                trusted.getOutputStream().write(9);
                // 已认证会话仍占用转发名额；握手池被占满时它不能被拆掉。
                assertTrue(trusted.isConnected());
                assertFalse(trusted.isClosed());
            }
            await(() -> hub.pendingHandshakes() == 0);
            try (var next = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
                next.setSoTimeout(5000);
                next.connect(new InetSocketAddress("localhost", port), 5000);
                next.startHandshake();
                await(() -> hub.forwardingSessions() == 2);
            }
        }
    }

    @Test
    public void authenticatedHandshakeStillNeedsAFreeForwardingSlot() throws Exception {
        try (var hub = new ForwardingTransport(1, 1, 1);
             var first = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 4000, TLS_V2),
                    (session, writer) -> new Reader(writer), () -> {}, () -> {}).port();
            first.setSoTimeout(5000);
            first.connect(new InetSocketAddress("localhost", port), 5000);
            first.startHandshake();
            await(() -> hub.forwardingSessions() == 1);

            try (var second = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
                second.setSoTimeout(5000);
                second.connect(new InetSocketAddress("localhost", port), 5000);
                second.startHandshake();
                assertClosed(second);
            }
            await(() -> hub.rejectedSessions() == 1 && hub.forwardingSessions() == 1);
            assertFalse(first.isClosed());
        }
    }

    @Test
    public void handshakeObserverRecordsAcceptAndQuotaReject() throws Exception {
        var outcomes = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try (var hub = new ForwardingTransport(1, 1, 1);
             var trusted = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
            hub.addHandshakeObserver(event -> outcomes.add(event.outcome()));
            int port = hub.listenTls(new InetSocketAddress(LOOPBACK, 0), 0,
                    tls(TUNNEL_RESPONSE, "hub", "trusted-request", 4000, TLS_V2),
                    (session, writer) -> new Reader(writer), () -> {}, () -> {}).port();
            trusted.setSoTimeout(5000);
            trusted.connect(new InetSocketAddress("localhost", port), 5000);
            trusted.startHandshake();
            await(() -> outcomes.contains(ForwardingTransport.HANDSHAKE_ACCEPTED));

            try (var second = tls(TUNNEL_REQUEST, "request", "trusted-hub", 5000, TLS_V2).newClientSocket()) {
                second.setSoTimeout(5000);
                second.connect(new InetSocketAddress("localhost", port), 5000);
                second.startHandshake();
                assertClosed(second);
            }
            await(() -> outcomes.contains(ForwardingTransport.HANDSHAKE_SESSION_QUOTA));
        }
    }

    @Test
    public void pendingHandshakeLimitCannotExceedSessionLimit() {
        assertThrows(IllegalArgumentException.class, () -> new ForwardingTransport(2, 2, 3));
        assertEquals(2, ForwardingTransport.pendingHandshakes(Map.of(), 2));
        assertEquals(32, ForwardingTransport.pendingHandshakes(Map.of(), 128));
        assertEquals(8, ForwardingTransport.pendingHandshakes(Map.of("maxPendingHandshakes", 8), 128));
        assertThrows(IllegalArgumentException.class,
                () -> ForwardingTransport.pendingHandshakes(Map.of("maxPendingHandshakes", 64), 32));
    }

    private static Reader proxy(ForwardingTransport.Session session, IWriter caller, String host, int port,
                                ForwardingTls tls) {
        return new Reader(caller) {
            private IWriter onward;

            @Override
            public int read(int id, byte[] bytes, int length) {
                if (onward == null) {
                    Reader echoBack = new Reader(caller) {
                        @Override public int read(int channel, byte[] reply, int count) {
                            caller.write(channel, reply, count);
                            return 0;
                        }
                    };
                    try {
                        onward = tls == null ? session.connect(host, port, echoBack)
                                : session.connectTls(host, port, echoBack, tls);
                    } catch (IOException e) {
                        return -1;
                    }
                }
                if (length != 0) onward.write(id, bytes, length);
                return 0;
            }
        };
    }

    private static class Reader implements IReader {
        private final IWriter writer;

        private Reader(IWriter writer) {
            assertNotNull(writer);
            this.writer = writer;
        }

        @Override public int begin(int id, String host, int port) { return 1; }
        @Override public int read(int id, byte[] bytes, int len) {
            if (len != 0) writer.write(id, bytes, len);
            return 0;
        }
        @Override public void end(int id) {}
        @Override public void error(int id, Exception failure) {}
    }

    private static ForwardingTls tls(ForwardUtils.ConfigSide side, String key, String trust, int timeout) throws IOException {
        return tls(side, key, trust, timeout, null);
    }

    private static ForwardingTls tls(ForwardUtils.ConfigSide side, String key, String trust, int timeout,
                                     ForwardingWireProtocol protocol) throws IOException {
        var tls = Map.of(
                "keyStore", store(key).toString(), "keyStorePasswordEnv", "KEY_PASSWORD",
                "trustStore", store(trust).toString(), "trustStorePasswordEnv", "TRUST_PASSWORD",
                "handshakeTimeoutMillis", timeout);
        var config = protocol == null ? Map.of("tls", tls) : Map.of("tls", tls, "wireProtocol", protocol.toString());
        return ForwardingTls.fromConfig(config, side, name -> PASSWORD).orElseThrow();
    }

    private static Socket localClient(int port) throws IOException {
        var socket = new Socket(LOOPBACK, port);
        socket.setSoTimeout(5000);
        return socket;
    }

    private static void assertRejected(SSLSocket socket, int port) throws IOException {
        socket.setSoTimeout(5000);
        socket.connect(new InetSocketAddress("localhost", port));
        try {
            socket.startHandshake();
            // In TLS 1.3 the peer's authentication alert may arrive just after startHandshake returns.
            socket.getOutputStream().write(37);
            assertClosed(socket);
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (IOException expected) {
            assertNotNull(expected);
        }
    }

    private static void assertClosed(Socket socket) throws IOException {
        try {
            assertEquals(-1, socket.getInputStream().read());
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (java.net.SocketException expected) {
            assertNotNull(expected);
        }
    }

    private static void assertTlsListenerClosed(Socket socket) throws IOException {
        try {
            // A plain socket may see a TLS alert record before the connection is closed.
            byte[] alert = socket.getInputStream().readNBytes(64);
            assertTrue(alert.length < 64);
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (java.net.SocketException expected) {
            assertNotNull(expected);
        }
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!done.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue("Expected state was not reached", done.getAsBoolean());
    }

    private static Path store(String name) {
        return STORES.getRoot().toPath().resolve(name + ".p12");
    }

    private static void identity(String name, String usage, String... extensions) throws Exception {
        var args = new ArrayList<>(List.of("-genkeypair", "-alias", name, "-dname", "CN=" + name,
                "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2", "-ext", "EKU=" + usage,
                "-keystore", store(name).toString(), "-storetype", "PKCS12", "-storepass", PASSWORD));
        for (String extension : extensions) args.addAll(List.of("-ext", extension));
        keytool(args);
    }

    private static void trust(String name, String certificate) throws Exception {
        String file = STORES.getRoot().toPath().resolve(name + ".cer").toString();
        keytool(List.of("-exportcert", "-alias", certificate, "-keystore", store(certificate).toString(),
                "-storepass", PASSWORD, "-file", file));
        keytool(List.of("-importcert", "-noprompt", "-alias", certificate, "-file", file,
                "-keystore", store(name).toString(), "-storetype", "PKCS12", "-storepass", PASSWORD));
    }

    private static void keytool(List<String> args) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", executable).toString());
        command.addAll(args);
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("keytool timed out");
        }
        assertEquals(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8), 0, process.exitValue());
    }
}
