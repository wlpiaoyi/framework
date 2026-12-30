package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * {@code proxy-server} 进程入口。
 * 从工作目录读取 {@code fw_config/lanproxy/server.json}，加载 TLS 凭据后监听客户端接入端口，
 * 并按 {@code dataFile} 中的预置映射启动对外端口。阶段 4 支持同一端口多会话、心跳和断线清理。管理 HTTP 仍不做。
 */
public final class ServerApp {
    private static final Logger log = LoggerFactory.getLogger(ServerApp.class);

    private ServerApp() {}

    public static void main(String[] args) {
        ClientAcceptServer acceptServer = null;
        MappingPortManager mappingPorts = null;
        try {
            ServerConfig config = ServerConfig.load();
            ServerTls tls = ServerTls.load(config.tls());
            log.info("[lanproxy-server] tls-ready keyStore={} handshakeTimeoutMillis={}",
                    config.tls().keyStore(), config.tls().handshakeTimeoutMillis());
            ClientStore clients = new ClientStore(Path.of(config.dataFile()).toAbsolutePath().normalize());
            ControlRegistry registry = new ControlRegistry();
            mappingPorts = new MappingPortManager(config, registry);
            mappingPorts.start(clients.loadAll());
            acceptServer = new ClientAcceptServer(config, tls, clients, registry, mappingPorts);
            log.info("[lanproxy-server] loaded bindAddress={} port={} dataFile={} maxConcurrentSessions={} timeOut={}",
                    config.bindAddress(), config.port(), config.dataFile(), config.maxConcurrentSessions(), config.timeOut());
            acceptServer.start();
            ClientAcceptServer runningAccept = acceptServer;
            MappingPortManager runningMappings = mappingPorts;
            Object lock = new Object();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("[lanproxy-server] shutdown-start");
                runningAccept.close();
                runningMappings.close();
                synchronized (lock) {
                    lock.notifyAll();
                }
            }, "lanproxy-server-shutdown"));
            synchronized (lock) {
                lock.wait();
            }
        } catch (Exception e) {
            log.error("[lanproxy-server] startup-failed cause={}", e.getMessage(), e);
            if (acceptServer != null) {
                acceptServer.close();
            }
            if (mappingPorts != null) {
                mappingPorts.close();
            }
            System.exit(1);
        }
    }
}
