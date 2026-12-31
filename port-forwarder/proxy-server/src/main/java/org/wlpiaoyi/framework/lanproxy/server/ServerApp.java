package org.wlpiaoyi.framework.lanproxy.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code proxy-server} 进程入口。
 * 从工作目录读取 {@code fw_config/lanproxy/server.json}，加载 TLS 凭据后监听客户端接入端口，
 * 扫描 {@code dataFile} 目录并按每个客户端一份 JSON 启动映射端口，再启动本机管理 HTTP。
 * 启动时从 {@code metricsFile} 目录按端口读回统计；每天本地 0 点和进程关闭时再按端口写回。
 * 阶段 8 启用连接配额，并在启动失败时给出可读原因。
 */
public final class ServerApp {
    private static final Logger log = LoggerFactory.getLogger(ServerApp.class);

    private ServerApp() {}

    /** 背景图配置了但文件不在时回退默认云母底，并留下可读日志。 */
    private static void logAppearance(ServerConfig.AppearanceConfig appearance) {
        logBackground("dark", appearance.dark());
        logBackground("light", appearance.light());
        log.info("[lanproxy-server] admin-glass glassClarity={} glassBlurPx={}",
                appearance.glassClarity(), appearance.glassBlurPx());
    }

    private static void logBackground(String theme, ServerConfig.BackgroundImage image) {
        if (image == null) {
            log.info("[lanproxy-server] admin-background-off theme={}", theme);
            return;
        }
        if (image.present()) {
            log.info("[lanproxy-server] admin-background-ready theme={} path={}", theme, image.configuredPath());
            return;
        }
        log.info("[lanproxy-server] admin-background-missing theme={} path={}", theme, image.configuredPath());
    }

    public static void main(String[] args) {
        ClientAcceptServer acceptServer = null;
        MappingPortManager mappingPorts = null;
        AdminHttpServer adminServer = null;
        PortMetrics metrics = null;
        boolean started = false;
        try {
            ServerConfig config = ServerConfig.load();
            ServerTls tls = ServerTls.load(config.tls());
            log.info("[lanproxy-server] tls-ready keyStore={} handshakeTimeoutMillis={}",
                    config.tls().keyStore(), config.tls().handshakeTimeoutMillis());
            ClientStore clients = new ClientStore(Path.of(config.dataFile()).toAbsolutePath().normalize());
            ControlRegistry registry = new ControlRegistry();
            metrics = new PortMetrics(Path.of(config.metricsFile()));
            // 启动只从各端口落地文件读回统计，不在启动过程中改写这些文件。
            metrics.load();
            SessionQuota quota = new SessionQuota(config.maxConcurrentSessions());
            mappingPorts = new MappingPortManager(config, registry, metrics, quota);
            var loadedClients = clients.loadAll();
            mappingPorts.start(loadedClients);
            metrics.retain(mappedPorts(loadedClients));
            metrics.startDailyPersist();
            acceptServer = new ClientAcceptServer(config, tls, clients, registry, mappingPorts, quota);
            AdminService adminService = new AdminService(clients, registry, mappingPorts, metrics);
            adminServer = new AdminHttpServer(config.admin(), adminService, config.appearance());
            log.info("[lanproxy-server] loaded bindAddress={} port={} dataFile={} metricsFile={} clients={} admin={}:{} maxConcurrentSessions={} timeOut={}",
                    config.bindAddress(), config.port(), config.dataFile(), config.metricsFile(), loadedClients.size(),
                    config.admin().bindAddress(), config.admin().port(),
                    config.maxConcurrentSessions(), config.timeOut());
            logAppearance(config.appearance());
            for (ClientRecord client : loadedClients) {
                log.info("[lanproxy-server] client-config clientId={} mappings={}",
                        client.clientId(), client.mappings().size());
            }
            acceptServer.start();
            adminServer.start();
            started = true;
            ClientAcceptServer runningAccept = acceptServer;
            MappingPortManager runningMappings = mappingPorts;
            AdminHttpServer runningAdmin = adminServer;
            PortMetrics runningMetrics = metrics;
            Object lock = new Object();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("[lanproxy-server] shutdown-start");
                runningAdmin.close();
                runningAccept.close();
                runningMappings.close();
                runningMetrics.close();
                synchronized (lock) {
                    lock.notifyAll();
                }
            }, "lanproxy-server-shutdown"));
            synchronized (lock) {
                lock.wait();
            }
        } catch (Exception e) {
            log.error("[lanproxy-server] startup-failed cause={}", e.getMessage(), e);
            if (adminServer != null) {
                adminServer.close();
            }
            if (acceptServer != null) {
                acceptServer.close();
            }
            if (mappingPorts != null) {
                mappingPorts.close();
            }
            if (metrics != null) {
                if (started) {
                    metrics.close();
                } else {
                    metrics.abort();
                }
            }
            System.exit(1);
        }
    }

    /** 当前配置里仍存在的映射端口，含停用端口。启动时用它丢掉已经删除的旧统计。 */
    private static Set<Integer> mappedPorts(List<ClientRecord> clients) {
        Set<Integer> ports = new HashSet<>();
        for (ClientRecord client : clients) {
            for (Mapping mapping : client.mappings()) {
                ports.add(mapping.inetPort());
            }
        }
        return ports;
    }
}
