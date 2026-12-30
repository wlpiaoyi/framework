package org.wlpiaoyi.framework.forwarding.response;

import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.io.IOException;

/**
 * response 模块的入口类（JVM 启动主类）。
 * 从 {@code fw_config/forwarding/response.json} 读取监听和 TLS 配置并启动服务。
 */
public class AppLoader {

    /**
     * 程序入口。
     *
     * @param args 命令行参数（当前未使用）
     */
    public static void main(String[] args) throws IOException {
        // 先应用进程配置，再创建会读取连接配额的 Server。
        ForwardUtils.loadMap(ForwardUtils.ConfigSide.TUNNEL_RESPONSE);
        try (Server server = new Server()) {
            // JVM 停止和 run() 返回都可能触发关闭；传输层的关闭操作可以重复调用。
            Runtime.getRuntime().addShutdownHook(new Thread(server::close, "fw-response-shutdown"));
            server.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
