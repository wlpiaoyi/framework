package org.wlpiaoyi.framework.forwarding.request;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.io.IOException;

/**
 * request 模块的入口类（JVM 启动主类）。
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
        ForwardUtils.loadMap(ForwardUtils.ConfigSide.REQUEST);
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
