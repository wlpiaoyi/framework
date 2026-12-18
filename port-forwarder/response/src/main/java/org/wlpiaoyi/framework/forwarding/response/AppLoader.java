package org.wlpiaoyi.framework.forwarding.response;

import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.io.IOException;

/**
 * response 模块的入口类（JVM 启动主类）。
 * 从 {@code fw_config/forwarding/response.json} 读取监听端口并启动服务。
 */
public class AppLoader {

    /**
     * 程序入口。
     *
     * @param args 命令行参数（当前未使用）
     */
    public static void main(String[] args) throws IOException {
        ForwardUtils.loadMap(ForwardUtils.ConfigSide.RESPONSE);
        int port = ForwardUtils.getResponseListenPort();
        try (Server server = new Server(port)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close, "fw-response-shutdown"));
            server.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
