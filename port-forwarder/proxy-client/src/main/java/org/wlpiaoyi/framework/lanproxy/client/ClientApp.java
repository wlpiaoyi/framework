package org.wlpiaoyi.framework.lanproxy.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code proxy-client} 进程入口。
 * 从工作目录读取 {@code fw_config/lanproxy/client.json}，连接服务器并完成 token 认证。
 * 阶段 3 认证成功后处理服务器下发的 {@code CONNECT}，按次连接内网。日志不输出 token。
 */
public final class ClientApp {
    private static final Logger log = LoggerFactory.getLogger(ClientApp.class);

    private ClientApp() {}

    public static void main(String[] args) {
        ControlClient control = null;
        try {
            ClientConfig config = ClientConfig.load();
            ClientTls tls = ClientTls.load(config.tls());
            control = new ControlClient(config, tls);
            log.info("[lanproxy-client] loaded clientId={} server={}:{} trustStore={}",
                    config.clientId(), config.serverHost(), config.serverPort(), config.tls().trustStore());
            ControlClient running = control;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("[lanproxy-client] shutdown-start clientId={}", config.clientId());
                running.close();
            }, "lanproxy-client-shutdown"));
            control.connectAndAuthenticate();
            control.readUntilClosed();
        } catch (Exception e) {
            log.error("[lanproxy-client] startup-or-control-failed cause={}", e.getMessage(), e);
            if (control != null) {
                control.close();
            }
            System.exit(1);
        }
    }
}
