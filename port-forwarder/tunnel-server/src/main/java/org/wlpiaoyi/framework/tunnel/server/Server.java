package org.wlpiaoyi.framework.tunnel.server;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTls;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.tunnel.server.web.TokenRuntime;
import org.wlpiaoyi.framework.tunnel.server.web.WebAdminRuntime;
import org.wlpiaoyi.framework.tunnel.server.web.WebManagementConfig;
import org.wlpiaoyi.framework.utils.MapUtils;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import java.io.IOException;
import java.util.function.BiFunction;

/**
 * response 模块的核心服务端启动器。
 * <p>
 * 负责监听单一隧道端口。启用 TLS 时，传输层先完成 request 的 mTLS 认证和协议校验，
 * 然后才分配 {@link ServerReader} 解析帧，并按帧内目标地址发起出站 TCP 连接。
 * 管理端启用时先绑定管理端口，再监听隧道端口。
 * </p>
 */
@Slf4j
public class Server implements AutoCloseable {

    private final ForwardingTransport transport = ForwardingTransport.fromConfig();
    private WebAdminRuntime admin;
    private TokenRuntime tokenRuntime = TokenRuntime.DISABLED;
    private boolean closed;

    /**
     * 启动监听，阻塞运行直到服务停止。
     *
     * @throws IOException 监听配置、TLS 凭据、管理端口或隧道端口绑定失败时抛出
     * @throws InterruptedException 若主线程被中断
     */
    public void run() throws IOException, InterruptedException {
        WebManagementConfig web = WebManagementConfig.fromProcessConfig();
        if (web.enabled()) {
            admin = WebAdminRuntime.start(web, transport);
            tokenRuntime = admin.runtime();
        }
        var address = ForwardUtils.getResponseBindEndpoint();
        var tls = ForwardingTls.fromConfig(ForwardUtils.ConfigSide.TUNNEL_RESPONSE);
        var wireProtocol = tls.map(ForwardingTls::wireProtocol).orElse(ForwardingWireProtocol.LEGACY_V1);
        int timeOut = MapUtils.getInteger(ForwardUtils.getCONFIG_MAP(), "timeOut", 60);
        String mode = tls.isPresent() ? "mTLS" : "TCP (no mTLS)";
        log.info("[fw-res] bootstrap transport={} protocol={} listen={} buffer={}B timeout={}s tokens={}",
                mode, wireProtocol, address, ForwardUtils.BUFF_CACHE_SIZE, timeOut,
                ForwardingRequestTokens.enabledCount());
        log.info("[fw-res] request-tokens enabled={}", ForwardingRequestTokens.enabledNames());
        Runnable onBound = () -> log.info("[fw-res] {} listening address={}", mode, address);
        Runnable onStopped = () -> log.info("[fw-res] listener stopped address={}", address);
        TokenRuntime runtime = tokenRuntime;
        BiFunction<ForwardingTransport.Session, IWriter, IReader> readerFactory =
                (session, writer) -> new ServerReader(session, wireProtocol, writer, runtime);
        // 监听模式在启动时确定，同一端口不会在 TLS 与普通 TCP 间自动切换。
        var listener = tls.isPresent()
                ? transport.listenTls(address, timeOut, tls.get(), readerFactory, onBound, onStopped)
                : transport.listen(address, timeOut, readerFactory, onBound, onStopped);
        listener.await();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (admin != null) admin.close();
        transport.close();
        if (admin != null) admin.persist();
    }
}
