# 在 Linux 上用 Docker Compose 启动 proxy-server

这份配置只启动后端 `proxy-server`，容器用 Java 21 运行 `proxy-server.jar`，不启动 `proxy-client`。部署机需要 Docker Engine 和 Docker Compose 插件（`docker compose`），不需要安装宿主机 Java。

## 准备文件

1. 在有 JDK 21 和 Maven 的构建机上，从仓库根目录执行 `mvn -pl port-forwarder/proxy-server -am package`。把 `port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar` 复制到部署目录并改名为 `proxy-server.jar`。
2. 把 [docker-compose.yml](cmd/docker/docker-compose.yml) 和 `fw_config/lanproxy` 放到同一部署目录。部署 `server.json`、`clients/`、`metrics/`，以及 `tls/server.p12`。`server.json` 的 `metricsFile` 必须落在已挂载的 `metrics/` 目录内。若 `server.json` 配置了 `background-img-dark` 或 `background-img-light`，把对应图片放到同一相对路径。已有的 PKCS#12 文件可直接在 Linux 上使用；[TLS 凭据](tls-credentials.md)中的命令是 PowerShell / 批处理示例，可以在另一台机器生成文件后再部署。
3. 把部署用的 `server.json` 中的 `bindAddress` 保持或改为 `0.0.0.0`，让接入端口和映射端口在宿主机所有接口上监听；`port` 保持 `4900`。
4. `admin.bindAddress` 保持 `127.0.0.1`。当前 Compose 使用 Linux 宿主机网络，管理 HTTP 直接绑在宿主机回环地址上。`admin.port` 保持 `8090`。
5. 当前 Compose 使用 `network_mode: host`。管理台新增或修改 `inetPort` 后，对应端口立即在宿主机监听，不必改 YAML，也不必重建容器。仓库示例 `office-a` 使用 `8080`。若改回桥接网络，删除 `network_mode`，启用文件中已注释的方案 1 `ports`，把预留段改成实际范围，并把 `admin.bindAddress` 改为 `0.0.0.0`。

### 部署目录示例

```text
/opt/lanproxy-server/
├── .env
├── docker-compose.yml
├── proxy-server.jar
├── .logs/
└── fw_config/
    └── lanproxy/
        ├── server.json
        ├── bg/
        │   ├── Dark.jpg
        │   └── Light.jpeg
        ├── clients/
        │   └── office-a.json
        ├── metrics/
        └── tls/
            └── server.p12
```

`/opt/lanproxy-server/` 可以换成其他目录，保持上述相对路径即可。启动前进入 `docker-compose.yml` 所在目录。`clients/` 必须可写，管理台会改写其中的客户端 JSON。`metrics/` 必须可写。容器启动时从 `server.json` 的 `metricsFile` 读回统计；每天本地 0 点和容器停止时再写回该文件。已有的 `port-metrics.json` 要一并放到 `metrics/`，否则重启后统计从 0 开始。`server.json`、`tls/` 以只读方式挂载；`bg/` 仅在配置了深浅色背景图时需要。

## 配置密码

把 [`.env.example`](cmd/docker/.env.example) 复制到部署目录，首次部署时执行 `cp .env.example .env`。编辑 `.env`，将 Demo 密码替换为密钥库和管理台的实际密码。

Compose 会从部署目录自动读取 `.env` 并把变量传给容器，不需要每次 `export`。不要提交实际使用的 `.env`；如果终端已导出同名变量，终端的值优先。

## 启动与查看日志

在 Linux 的部署目录执行：

```sh
docker-compose up -d
docker-compose logs -f proxy-server
```

容器和 Java 日志均使用东八区（`Asia/Shanghai`，UTC+08:00）。同一份日志还会写到部署目录 `.logs/lanproxy-server-info.log`，ERROR 另写入 `.logs/lanproxy-server-error.log`。

`docker-compose ps` 中的容器名为 `port-forwarder-proxy-server`，可在 `docker-compose.yml` 的 `container_name` 中修改。镜像仍是 `eclipse-temurin:21-jre`。服务名仍是 `proxy-server`，`docker-compose logs -f proxy-server` 不用改。

## 查看进程

在部署目录执行：

```sh
# 查看运行中的容器：NAME 为 port-forwarder-proxy-server，STATUS 为 Up 表示在运行。
# 宿主机网络下 PORTS 列通常为空，端口以 Java 实际监听为准。
docker-compose ps

# 同时列出已退出的容器，STATUS 为 Exited (code) 时用 docker-compose logs proxy-server 查看退出原因
docker-compose ps -a

# 查看 proxy-server 容器内的进程，应能看到 java -Duser.timezone=Asia/Shanghai -jar proxy-server.jar
docker-compose top proxy-server
```

`ps`、`top`、`logs` 后面跟的是服务名 `proxy-server`，不是容器名 `port-forwarder-proxy-server`。

## 进入容器

容器必须已经在运行。在部署目录执行：

```sh
docker-compose exec proxy-server sh
```

## 管理台

在部署机浏览器打开 `http://127.0.0.1:8090/`。用户名是 `server.json` 里的 `admin.username`，密码来自 `.env` 的 `LANPROXY_ADMIN_PASSWORD`。

`proxy-client` 仍部署在内网机器上，不放进这份 Compose。客户端的 `serverHost` / `serverPort` 要指向宿主机对外可达的接入地址和 `4900`。
