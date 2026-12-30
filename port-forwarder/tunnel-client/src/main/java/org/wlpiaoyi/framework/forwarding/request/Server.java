package org.wlpiaoyi.framework.forwarding.request;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingConsoleDashboard;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingPortStats;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTls;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.utils.MapUtils;

import java.io.IOException;

/**
 * request 模块的核心服务端启动器。
 * <p>
 * 负责根据配置文件 {@code fw_config/forwarding/request.json} 中的 {@code dict} 映射，
 * 在本地启动多个监听端口。每个端口对应一个远端目标地址，
 * 形成“本地应用 → request 监听端口 → response（Hub）→ 真实目标”的转发链路。
 * 配置启用 mTLS 时，它只保护 request 与 response 之间的隧道。
 * </p>
 * <p>
 * 面板模式（{@code outputMode=dashboard}）下，还会启动 {@link ForwardingConsoleDashboard}
 * 在控制台周期性刷新端口流量监控表格。
 * </p>
 */
@Slf4j
public class Server implements AutoCloseable {

    private final ForwardingTransport transport = ForwardingTransport.fromConfig();

    /** 每个监听端口独立 accept，所有端口共享本进程的转发配额。 */
    public void run() throws IOException {
        // 在绑定任何本地端口前校验共用的 Hub 地址与 TLS 凭据。
        var hub = ForwardUtils.getHubEndpoint();
        var tls = ForwardingTls.fromConfig(ForwardUtils.ConfigSide.TUNNEL_REQUEST);
        // 仅面板模式初始化端口统计并启动控制台监控面板
        if (ForwardUtils.isDashboardEnabled()) {
            ForwardingPortStats.initFromDict();
            ForwardingConsoleDashboard.start();
        }
        int timeOut = MapUtils.getInteger(ForwardUtils.getCONFIG_MAP(), "timeOut", 60);
        var wireProtocol = tls.map(ForwardingTls::wireProtocol).orElse(ForwardingWireProtocol.LEGACY_V1);
        log.info("[fw-req] bootstrap hub={} transport={} protocol={} listenEntries={} buffer={}B timeout={}s",
                ForwardUtils.getResponseServerAddress(), tls.isPresent() ? "mTLS" : "TCP (no mTLS)", wireProtocol, ForwardUtils.getDict().size(),
                ForwardUtils.BUFF_CACHE_SIZE, timeOut);

        ForwardUtils.getDict().forEach((k, v) -> {
            int port = Integer.parseInt(k.toString());
            try {
                String target = ForwardUtils.getRequestServerAddress(port);
                transport.listen(port, timeOut, (session, writer) -> new ServerReader(port, session, hub, tls, writer),
                        () -> {
                            ForwardingPortStats.markListenRunning(port);
                            log.info("[fw-req] listen port={} -> target {}", port, target);
                        },
                        () -> ForwardingPortStats.markListenStopped(port));
            } catch (IOException e) {
                // 单个端口绑定失败记为 STOPPED，其余端口仍继续启动。
                ForwardingPortStats.markListenStopped(port);
                log.error("[fw-req] listen failed port={}", port, e);
            }
        });
    }

    @Override
    public void close() {
        transport.close();
        ForwardingConsoleDashboard.stop();
    }
}
