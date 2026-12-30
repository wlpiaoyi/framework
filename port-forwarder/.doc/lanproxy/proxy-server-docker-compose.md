# 在 Linux 上用 Docker Compose 启动 proxy-server

这份配置只启动后端 `proxy-server`，容器用 Java 21 运行 `proxy-server.jar`，不启动 `proxy-client`。部署机需要 Docker Engine 和 Docker Compose 插件（`docker compose`），不需要安装宿主机 Java。

## 准备文件

1. 在有 JDK 21 和 Maven 的构建机上，从仓库根目录执行 `mvn -pl port-forwarder/proxy-server -am package`。把 `port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar` 复制到部署目录并改名为 `proxy-server.jar`。
2. 把 [docker-compose.yml](cmd/docker/docker-compose.yml) 和 `fw_config/lanproxy` 放到同一部署目录。部署 `server.json`、`clients/`，以及 `tls/server.p12`。已有的 PKCS#12 文件可直接在 Linux 上使用；[TLS 凭据](tls-credentials.md)中的命令是 PowerShell / 批处理示例，可以在另一台机器生成文件后再部署。
3. 把部署用的 `server.json` 中的 `bindAddress` 改为 `0.0.0.0`，让 Docker 映射的流量能到达容器内的接入端口和映射端口；`port` 保持 `4900`。
4. 把 `admin.bindAddress` 改为 `0.0.0.0`。Compose 把管理端口发布为宿主机 `127.0.0.1:8090`，容器内仍只应通过这个本机映射访问管理台。`admin.port` 保持 `8090`。
5. 按 `clients/*.json` 里的 `inetPort` 核对 Compose 的 `ports`。当前仓库示例 `office-a` 使用 `8080`。管理台新增映射端口后，把对应宿主机端口补进 Compose，再重新执行 `docker compose up -d`。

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
        ├── clients/
        │   └── office-a.json
        └── tls/
            └── server.p12
```

`/opt/lanproxy-server/` 可以换成其他目录，保持上述相对路径即可。启动前进入 `docker-compose.yml` 所在目录。`clients/` 必须可写，管理台会改写其中的客户端 JSON。`server.json` 和 `tls/` 以只读方式挂载。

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
# 查看运行中的容器：NAME 为 port-forwarder-proxy-server，STATUS 为 Up 表示在运行，PORTS 为端口映射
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
