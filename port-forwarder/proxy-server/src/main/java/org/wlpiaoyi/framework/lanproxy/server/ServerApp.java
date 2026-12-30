package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * {@code proxy-server} 进程入口。
 * 从工作目录读取 {@code fw_config/lanproxy/server.json}，加载 TLS 凭据后监听客户端接入端口，
 * 并扫描 {@code dataFile} 目录，按每个客户端一份 JSON 启动各自映射端口。
 * 阶段 5 支持多个客户端同时在线；一个客户端离线只影响它自己的映射。管理 HTTP 仍不做。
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
            var loadedClients = clients.loadAll();
            mappingPorts.start(loadedClients);
            acceptServer = new ClientAcceptServer(config, tls, clients, registry, mappingPorts);
            log.info("[lanproxy-server] loaded bindAddress={} port={} dataFile={} clients={} maxConcurrentSessions={} timeOut={}",
                    config.bindAddress(), config.port(), config.dataFile(), loadedClients.size(),
                    config.maxConcurrentSessions(), config.timeOut());
            for (ClientRecord client : loadedClients) {
                log.info("[lanproxy-server] client-config clientId={} mappings={}",
                        client.clientId(), client.mappings().size());
            }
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
