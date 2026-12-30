package org.wlpiaoyi.framework.lanproxy.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@code proxy-client} 进程入口。
 * 默认读取 {@code fw_config/lanproxy/client.json}。同一台机器跑第二个客户端时，把另一份配置路径作为第一个参数传入。
 * 连接服务器并完成 token 认证后，处理服务器下发的 {@code CONNECT}。
 * 控制连接失败或断开后关闭全部内网会话，再按退避重连。日志不输出 token。
 */
public final class ClientApp {
    private static final Logger log = LoggerFactory.getLogger(ClientApp.class);

    private ClientApp() {}

    public static void main(String[] args) {
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<ControlClient> current = new AtomicReference<>();
        Object reconnectWait = new Object();
        try {
            Path configPath = args.length > 0 ? Path.of(args[0]) : ClientConfig.DEFAULT_PATH;
            ClientConfig config = ClientConfig.load(configPath);
            ClientTls tls = ClientTls.load(config.tls());
            OutboundQuota quota = new OutboundQuota(config.maxOutboundSockets());
            log.info("[lanproxy-client] loaded clientId={} server={}:{} trustStore={} maxOutboundSockets={}",
                    config.clientId(), config.serverHost(), config.serverPort(),
                    config.tls().trustStore(), config.maxOutboundSockets());
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("[lanproxy-client] shutdown-start clientId={}", config.clientId());
                running.set(false);
                ControlClient control = current.get();
                if (control != null) control.close();
                synchronized (reconnectWait) {
                    reconnectWait.notifyAll();
                }
            }, "lanproxy-client-shutdown"));
            ReconnectPolicy policy = new ReconnectPolicy();
            while (running.get()) {
                ControlClient control = new ControlClient(config, tls, quota);
                current.set(control);
                try {
                    control.connectAndAuthenticate();
                    policy.reset();
                    control.readUntilClosed();
                } catch (Exception e) {
                    if (running.get()) {
                        log.info("[lanproxy-client] control-failed clientId={} cause={}",
                                config.clientId(), e.getClass().getSimpleName());
                    }
                } finally {
                    control.close();
                    current.compareAndSet(control, null);
                }
                if (!running.get()) break;
                int delay = policy.nextDelayMillis();
                log.info("[lanproxy-client] reconnect-wait clientId={} delayMillis={}", config.clientId(), delay);
                synchronized (reconnectWait) {
                    if (running.get()) {
                        reconnectWait.wait(delay);
                    }
                }
            }
        } catch (Exception e) {
            log.error("[lanproxy-client] startup-failed cause={}", e.getMessage(), e);
            ControlClient control = current.get();
            if (control != null) control.close();
            System.exit(1);
        }
    }
}
