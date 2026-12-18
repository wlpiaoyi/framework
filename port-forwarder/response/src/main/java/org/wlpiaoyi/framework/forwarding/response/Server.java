package org.wlpiaoyi.framework.forwarding.response;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTls;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.utils.MapUtils;

import java.io.IOException;

/**
 * response 模块的核心服务端启动器。
 * <p>
 * 负责监听单一端口，接收来自 request 模块的加密 {@link org.wlpiaoyi.framework.forwarding.utils.socket.model.RequestMessage}，
 * 解密后连接到真实目标服务器，再将目标响应加密回传。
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
        int timeOut = MapUtils.getInteger(ForwardUtils.getCONFIG_MAP(), "timeOut", 60);
        String mode = tls.isPresent() ? "mTLS" : "TCP (no mTLS)";
        log.info("[fw-res] bootstrap transport={} listen={} buffer={}B timeout={}s",
                mode, address, ForwardUtils.BUFF_CACHE_SIZE, timeOut);
        Runnable onBound = () -> log.info("[fw-res] {} listening address={}", mode, address);
        Runnable onStopped = () -> log.info("[fw-res] listener stopped address={}", address);
        var listener = tls.isPresent()
                ? transport.listenTls(address, timeOut, tls.get(), ServerReader::new, onBound, onStopped)
                : transport.listen(address, timeOut, ServerReader::new, onBound, onStopped);
        listener.await();
    }

    @Override
    public void close() {
        transport.close();
    }
}
