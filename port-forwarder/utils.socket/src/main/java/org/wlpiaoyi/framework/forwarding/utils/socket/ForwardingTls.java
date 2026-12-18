package org.wlpiaoyi.framework.forwarding.utils.socket;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Role-specific credentials for the request → Hub link. No system trust-store fallback. */
public final class ForwardingTls {
    private static final String PROTOCOL = "TLSv1.3";
    private static final int DEFAULT_TIMEOUT_MILLIS = 5000;

    private final SSLContext context;
    private final ForwardUtils.ConfigSide side;
    private final ForwardingWireProtocol wireProtocol;
    final int handshakeTimeoutMillis;
    final int connectTimeoutMillis;

    private ForwardingTls(SSLContext context, ForwardUtils.ConfigSide side, ForwardingWireProtocol wireProtocol,
                          int handshakeTimeoutMillis, int connectTimeoutMillis) {
        this.context = context;
        this.side = side;
        this.wireProtocol = wireProtocol;
        this.handshakeTimeoutMillis = handshakeTimeoutMillis;
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    /** Returns empty only when tls.enabled is explicitly false. */
    public static Optional<ForwardingTls> fromConfig(ForwardUtils.ConfigSide side) throws IOException {
        return fromConfig(ForwardUtils.getCONFIG_MAP(), side, System::getenv);
    }

    static Optional<ForwardingTls> fromConfig(Map<?, ?> config, ForwardUtils.ConfigSide side,
                                             Function<String, String> environment) throws IOException {
        if (config == null || !(config.get("tls") instanceof Map<?, ?> tls)) {
            throw new IOException("Missing required tls configuration for " + side);
        }
        var wireProtocol = ForwardingWireProtocol.fromConfig(config);
        if (tls.containsKey("enabled")) {
            if (!(tls.get("enabled") instanceof Boolean enabled)) {
                throw new IOException("Expected a boolean tls.enabled");
            }
            if (!enabled) {
                if (wireProtocol == ForwardingWireProtocol.TLS_V2) {
                    throw new IOException("wireProtocol tls-v2 requires TLS to be enabled");
                }
                return Optional.empty();
            }
        }
        int handshake = timeout(tls, "handshakeTimeoutMillis");
        int connect = side == ForwardUtils.ConfigSide.REQUEST ? timeout(tls, "connectTimeoutMillis") : 0;
        char[] keyPassword = password(tls, "keyStorePasswordEnv", environment);
        try {
            char[] trustPassword = password(tls, "trustStorePasswordEnv", environment);
            try {
                var keys = readStore(tls, "keyStore", keyPassword);
                var trust = readStore(tls, "trustStore", trustPassword);
                boolean hasKey = false;
                for (var aliases = keys.aliases(); aliases.hasMoreElements(); ) {
                    if (keys.entryInstanceOf(aliases.nextElement(), KeyStore.PrivateKeyEntry.class)) {
                        hasKey = true;
                        break;
                    }
                }
                if (!hasKey) throw new IOException("tls.keyStore must contain a private key and certificate chain");
                if (trust.size() == 0) throw new IOException("tls.trustStore must contain trusted certificates");
                for (var aliases = trust.aliases(); aliases.hasMoreElements(); ) {
                    if (!trust.isCertificateEntry(aliases.nextElement())) {
                        throw new IOException("tls.trustStore must contain only trusted certificates");
                    }
                }

                var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                km.init(keys, keyPassword);
                var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tm.init(trust);
                var context = SSLContext.getInstance(PROTOCOL);
                context.init(km.getKeyManagers(), tm.getTrustManagers(), null);
                return Optional.of(new ForwardingTls(context, side, wireProtocol, handshake, connect));
            } finally {
                Arrays.fill(trustPassword, '\0');
            }
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot initialize TLS credentials for " + side, e);
        } finally {
            Arrays.fill(keyPassword, '\0');
        }
    }

    public ForwardingWireProtocol wireProtocol() {
        return wireProtocol;
    }

    private void configure(SSLParameters parameters) {
        parameters.setProtocols(new String[]{PROTOCOL});
        if (wireProtocol.alpn != null) {
            parameters.setApplicationProtocols(new String[]{wireProtocol.alpn});
        }
    }

    /** Checks the actual session after the handshake, before exchanging any application frames. */
    SSLSession verifyNegotiatedSession(SSLSocket socket) throws SSLHandshakeException {
        var session = socket.getSession();
        if (!PROTOCOL.equals(session.getProtocol())) {
            throw new SSLHandshakeException("Hub tunnel requires " + PROTOCOL);
        }
        if (wireProtocol.alpn != null && !wireProtocol.alpn.equals(socket.getApplicationProtocol())) {
            throw new SSLHandshakeException("Hub tunnel protocol not negotiated: " + wireProtocol.alpn);
        }
        return session;
    }

    SSLServerSocket newListener(InetSocketAddress address) throws IOException {
        if (side != ForwardUtils.ConfigSide.RESPONSE) throw new IllegalStateException("Expected Hub TLS credentials");
        var listener = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        try {
            var parameters = listener.getSSLParameters();
            configure(parameters);
            parameters.setNeedClientAuth(true);
            listener.setSSLParameters(parameters);
            listener.bind(address);
            return listener;
        } catch (IOException | RuntimeException | Error e) {
            try {
                listener.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    SSLSocket newClientSocket() throws IOException {
        if (side != ForwardUtils.ConfigSide.REQUEST) throw new IllegalStateException("Expected request TLS credentials");
        var socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            var parameters = socket.getSSLParameters();
            configure(parameters);
            // JSSE's endpoint identification algorithm also works for raw TLS, without HTTP.
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            return socket;
        } catch (RuntimeException | Error e) {
            try {
                socket.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    static void requireServerSan(SSLSocket socket, String host) throws IOException {
        // JSSE already checked the name. Require a SAN of the correct type so DNS never falls back to CN.
        int type = host.indexOf(':') >= 0 || host.matches("(\\d{1,3}\\.){3}\\d{1,3}") ? 7 : 2;
        try {
            var certificate = (X509Certificate) socket.getSession().getPeerCertificates()[0];
            var names = certificate.getSubjectAlternativeNames();
            if (names != null) {
                for (var name : names) {
                    if (Integer.valueOf(type).equals(name.getFirst())) return;
                }
            }
        } catch (CertificateParsingException e) {
            throw new IOException("Cannot read Hub certificate subject alternative names", e);
        }
        throw new SSLPeerUnverifiedException("Hub certificate must contain a subject alternative name for its address type");
    }

    private static KeyStore readStore(Map<?, ?> tls, String field, char[] password)
            throws IOException, GeneralSecurityException {
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(Path.of(text(tls, field)))) {
            store.load(input, password);
        } catch (IOException e) {
            throw new IOException("Cannot load tls." + field, e);
        }
        return store;
    }

    private static char[] password(Map<?, ?> tls, String field, Function<String, String> environment) throws IOException {
        String variable = text(tls, field);
        String secret = environment.apply(variable);
        if (secret == null || secret.isEmpty()) throw new IOException("Missing password environment variable: " + variable);
        return secret.toCharArray();
    }

    private static String text(Map<?, ?> tls, String field) throws IOException {
        if (tls.get(field) instanceof String value && !value.isBlank()) return value;
        throw new IOException("Expected a non-empty tls." + field);
    }

    private static int timeout(Map<?, ?> tls, String field) throws IOException {
        if (!tls.containsKey(field)) return DEFAULT_TIMEOUT_MILLIS;
        if (tls.get(field) instanceof Number number) {
            double value = number.doubleValue();
            if (value >= 1 && value <= Integer.MAX_VALUE && value == Math.rint(value)) return (int) value;
        }
        throw new IOException("Expected a positive integer tls." + field);
    }
}
