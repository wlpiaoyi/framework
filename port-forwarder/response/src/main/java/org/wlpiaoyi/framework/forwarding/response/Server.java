package org.wlpiaoyi.framework.forwarding.response;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTls;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.utils.MapUtils;
import org.wlpiaoyi.framework.utils.socket.IReader;

import java.io.IOException;
import java.util.function.Function;

/**
 * response 模块的核心服务端启动器。
 * <p>
 * 负责监听单一端口，按配置的协议在 request 模块与真实目标服务器间转发数据。
 * </p>
 * <p>
 * 每个新连接会分配一个 {@link ServerReader} 实例处理读取逻辑。
 * </p>
 */
@Slf4j
public class Server implements AutoCloseable {

    private final ForwardingTransport transport = ForwardingTransport.fromConfig();

    /**
     * 启动监听，阻塞运行直到服务停止。
     *
     * @throws InterruptedException 若主线程被中断
     */
    public void run() throws IOException, InterruptedException {
        var address = ForwardUtils.getResponseBindEndpoint();
        var tls = ForwardingTls.fromConfig(ForwardUtils.ConfigSide.RESPONSE);
        var wireProtocol = tls.map(ForwardingTls::wireProtocol).orElse(ForwardingWireProtocol.LEGACY_V1);
        int timeOut = MapUtils.getInteger(ForwardUtils.getCONFIG_MAP(), "timeOut", 60);
        String mode = tls.isPresent() ? "mTLS" : "TCP (no mTLS)";
        log.info("[fw-res] bootstrap transport={} protocol={} listen={} buffer={}B timeout={}s",
                mode, wireProtocol, address, ForwardUtils.BUFF_CACHE_SIZE, timeOut);
        Runnable onBound = () -> log.info("[fw-res] {} listening address={}", mode, address);
        Runnable onStopped = () -> log.info("[fw-res] listener stopped address={}", address);
        Function<ForwardingTransport.Session, IReader> readerFactory = session -> new ServerReader(session, wireProtocol);
        var listener = tls.isPresent()
                ? transport.listenTls(address, timeOut, tls.get(), readerFactory, onBound, onStopped)
                : transport.listen(address, timeOut, readerFactory, onBound, onStopped);
        listener.await();
    }

    @Override
    public void close() {
        transport.close();
    }
}
