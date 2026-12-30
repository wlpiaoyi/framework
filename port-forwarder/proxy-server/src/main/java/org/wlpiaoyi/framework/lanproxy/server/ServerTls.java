package org.wlpiaoyi.framework.lanproxy.server;

import org.wlpiaoyi.framework.lanproxy.protocol.ProxyProtocol;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

/**
 * 为 {@code proxy-server} 加载服务器证书并创建 TLS 1.3 监听。
 * 首期不做客户端证书认证，身份在握手后的 {@code AUTH} 帧里用 token 校验。
 * 密码从环境变量读取，用完后清掉临时字符数组，不写日志。
 */
final class ServerTls {
    private static final String PROTOCOL = "TLSv1.3";

    private final SSLContext context;
    private final int handshakeTimeoutMillis;

    private ServerTls(SSLContext context, int handshakeTimeoutMillis) {
        this.context = context;
        this.handshakeTimeoutMillis = handshakeTimeoutMillis;
    }

    /**
     * 加载 PKCS#12 密钥库并初始化只启用 TLS 1.3 的上下文。
     *
     * @throws IOException 环境变量缺失、密钥库打不开，或库中没有私钥
     */
    static ServerTls load(ServerConfig.TlsConfig tls) throws IOException {
        String passwordValue = System.getenv(tls.keyStorePasswordEnv());
        if (passwordValue == null || passwordValue.isEmpty()) {
            throw new IOException("Missing password environment variable: " + tls.keyStorePasswordEnv());
        }
        char[] password = passwordValue.toCharArray();
        try {
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(Path.of(tls.keyStore()))) {
                keys.load(input, password);
            }
            boolean hasKey = false;
            for (var aliases = keys.aliases(); aliases.hasMoreElements(); ) {
                if (keys.entryInstanceOf(aliases.nextElement(), KeyStore.PrivateKeyEntry.class)) {
                    hasKey = true;
                    break;
                }
            }
            if (!hasKey) throw new IOException("tls.keyStore must contain a private key and certificate chain");
            KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            km.init(keys, password);
            SSLContext context = SSLContext.getInstance(PROTOCOL);
            // 不设置 TrustManager：接入端口不要求客户端证书。
            context.init(km.getKeyManagers(), null, null);
            return new ServerTls(context, tls.handshakeTimeoutMillis());
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot initialize server TLS credentials", e);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    int handshakeTimeoutMillis() {
        return handshakeTimeoutMillis;
    }

    /**
     * 绑定接入端口，并限制协议为 TLS 1.3、ALPN 为 {@code lanproxy/1}。
     *
     * @throws IOException 端口绑定失败
     */
    SSLServerSocket bind(String bindAddress, int port) throws IOException {
        SSLServerSocket listener = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        try {
            SSLParameters parameters = listener.getSSLParameters();
            parameters.setProtocols(new String[]{PROTOCOL});
            parameters.setApplicationProtocols(new String[]{ProxyProtocol.ALPN});
            parameters.setNeedClientAuth(false);
            listener.setSSLParameters(parameters);
            listener.bind(new InetSocketAddress(bindAddress, port));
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

    /**
     * 握手完成后核对实际协商结果。版本或 ALPN 不符时抛出，调用方关闭该连接。
     */
    static void verifyNegotiatedSession(SSLSocket socket) throws SSLHandshakeException {
        var session = socket.getSession();
        if (!PROTOCOL.equals(session.getProtocol())) {
            throw new SSLHandshakeException("lanproxy requires " + PROTOCOL);
        }
        if (!ProxyProtocol.ALPN.equals(socket.getApplicationProtocol())) {
            throw new SSLHandshakeException("lanproxy protocol not negotiated: " + ProxyProtocol.ALPN);
        }
    }
}
