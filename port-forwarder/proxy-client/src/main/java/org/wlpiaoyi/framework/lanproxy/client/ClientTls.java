package org.wlpiaoyi.framework.lanproxy.client;

import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocol;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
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

/**
 * 为 {@code proxy-client} 加载服务器信任库，并建立 TLS 1.3 连接。
 * 连接时校验服务器证书、主机名/IP 和 SAN 类型，再确认 ALPN 为 {@code lanproxy/1}。
 * 任一步失败都关闭本次 socket，不发送 {@code AUTH}。
 */
final class ClientTls {
    private static final String PROTOCOL = "TLSv1.3";

    private final SSLContext context;
    private final int connectTimeoutMillis;
    private final int handshakeTimeoutMillis;

    private ClientTls(SSLContext context, int connectTimeoutMillis, int handshakeTimeoutMillis) {
        this.context = context;
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.handshakeTimeoutMillis = handshakeTimeoutMillis;
    }

    /**
     * 加载只含受信证书的 PKCS#12 信任库。
     *
     * @throws IOException 环境变量缺失、信任库打不开，或库中混入非证书条目
     */
    static ClientTls load(ClientConfig.TlsConfig tls) throws IOException {
        String passwordValue = System.getenv(tls.trustStorePasswordEnv());
        if (passwordValue == null || passwordValue.isEmpty()) {
            throw new IOException("Missing password environment variable: " + tls.trustStorePasswordEnv());
        }
        char[] password = passwordValue.toCharArray();
        try {
            KeyStore trust = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(Path.of(tls.trustStore()))) {
                trust.load(input, password);
            }
            if (trust.size() == 0) throw new IOException("tls.trustStore must contain trusted certificates");
            for (var aliases = trust.aliases(); aliases.hasMoreElements(); ) {
                if (!trust.isCertificateEntry(aliases.nextElement())) {
                    throw new IOException("tls.trustStore must contain only trusted certificates");
                }
            }
            TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(trust);
            SSLContext context = SSLContext.getInstance(PROTOCOL);
            context.init(null, tm.getTrustManagers(), null);
            return new ClientTls(context, tls.connectTimeoutMillis(), tls.handshakeTimeoutMillis());
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot initialize client TLS credentials", e);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    /**
     * 连接服务器并完成握手与证书校验。
     *
     * @return 已可读写应用帧的 socket
     * @throws IOException 连接、握手、主机名或 ALPN 校验失败
     */
    SSLSocket connect(String host, int port) throws IOException {
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setProtocols(new String[]{PROTOCOL});
            parameters.setApplicationProtocols(new String[]{ProxyProtocol.ALPN});
            // HTTPS 是 JSSE 的主机名校验算法名，这里并不改用 HTTP。
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMillis);
            socket.setSoTimeout(handshakeTimeoutMillis);
            socket.startHandshake();
            verifyNegotiatedSession(socket);
            requireServerSan(socket, host);
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException | RuntimeException | Error e) {
            try {
                socket.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    /**
     * 握手完成后核对实际协商结果。版本或 ALPN 不符时抛出，调用方关闭本次连接。
     */
    private static void verifyNegotiatedSession(SSLSocket socket) throws SSLHandshakeException {
        var session = socket.getSession();
        if (!PROTOCOL.equals(session.getProtocol())) {
            throw new SSLHandshakeException("lanproxy requires " + PROTOCOL);
        }
        if (!ProxyProtocol.ALPN.equals(socket.getApplicationProtocol())) {
            throw new SSLHandshakeException("lanproxy protocol not negotiated: " + ProxyProtocol.ALPN);
        }
    }

    /**
     * JSSE 已按主机名校验后，再要求证书带有对应类型的 SAN：IP 用类型 7，域名用类型 2。
     * 不接受只靠 CN 匹配的证书。
     */
    private static void requireServerSan(SSLSocket socket, String host) throws IOException {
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
            throw new IOException("Cannot read server certificate subject alternative names", e);
        }
        throw new SSLPeerUnverifiedException("Server certificate must contain a subject alternative name for its address type");
    }
}
