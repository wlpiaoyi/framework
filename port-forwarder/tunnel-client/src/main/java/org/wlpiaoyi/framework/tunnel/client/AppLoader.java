package org.wlpiaoyi.framework.tunnel.client;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;

import java.io.IOException;

/**
 * request 模块的入口类（JVM 启动主类）。
 * 启动前读取 {@code request.json} 和其中的 {@code req-token}。
 * 独立的非守护监听线程保持进程存活；JVM 停止时关闭转发会话。
 */
@Slf4j
public class AppLoader {

    /**
     * 程序入口。
     *
     * @param args 命令行参数（当前未使用）
     */
    public static void main(String[] args) throws IOException {
        // Server 构造时会读取连接配额，因此必须先加载并校验 request 配置。
        ForwardUtils.loadMap(ForwardUtils.ConfigSide.TUNNEL_REQUEST);
        ForwardingRequestTokens.loadClientToken();
        Server server = new Server();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "fw-request-shutdown"));
        try {
            server.run();
        } catch (RuntimeException e) {
            server.close();
            log.error("[fw-req] startup failed", e);
        }
    }
}
