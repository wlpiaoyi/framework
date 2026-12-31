# 在 Linux 上用 Docker Compose 启动 tunnel-server

这份配置只启动后端 `tunnel-server`，容器用 Java 21 运行 `tunnel-server.jar`，不启动 `tunnel-client`。部署机需要 Docker Engine 和 Docker Compose 插件（`docker compose`），不需要安装宿主机 Java。当前 Compose 部署的安全问题见 [安全问题记录 §6](security-issues.md#6-docker-compose-部署-tunnel-server)。

## 准备文件

1. 在有 JDK 21 和 Maven 的构建机上，从仓库根目录执行 `mvn -pl port-forwarder/tunnel-server -am package`。把 `port-forwarder/tunnel-server/target/tunnel-server-1.0.2-JDK21.jar` 复制到部署目录并改名为 `tunnel-server.jar`。
2. 把 [docker-compose.yml](cmd/docker/docker-compose.yml) 和 `fw_config` 放到同一部署目录。部署 `fw_config/tunnel/response.json`、`fw_config/tunnel/req-tokens.json`、`fw_config/tunnel/token-metrics/` 及其引用的 `response.p12`、`response-trust.p12`。若 `response.json` 配置了 `background-img-dark` 或 `background-img-light`，把对应图片放到同一相对路径。已有的 PKCS#12 文件可直接在 Linux 上使用；[TLS 凭据生成指南](hub-mtls-credentials.md)中的命令是 PowerShell 示例，可以在另一台机器生成文件后再部署。
3. 把部署用的 `response.json` 中的 `bindAddress` 改为 `0.0.0.0`，让 Docker 映射的流量能到达容器内的服务；隧道 `port` 保持 `30010`，管理端口保持 `30011`，`wireProtocol` 保持 `tls-v2`，TLS 保持启用。

### 部署目录示例

使用示例 `response.json` 的默认证书路径时，宿主机目录如下：

```text
/opt/port-forwarder/
├── .env
├── docker-compose.yml
├── tunnel-server.jar
├── .logs/
└── fw_config/
    └── tunnel/
        ├── response.json
        ├── req-tokens.json
        ├── token-metrics/
        ├── bg/
        └── tls/
            ├── response.p12
            └── response-trust.p12
```

`/opt/port-forwarder/` 可以换成其他目录，保持上述相对路径即可。启动前进入 `docker-compose.yml` 所在目录。

从旧目录 `fw_config/forwarding` 升级时，部署机也要改过来。新 JAR 读取 `fw_config/tunnel/response.json`，该文件里的 `tls.keyStore` 和 `tls.trustStore` 必须写成 `fw_config/tunnel/tls/response.p12` 和 `fw_config/tunnel/tls/response-trust.p12`。证书文件放到 `fw_config/tunnel/tls/`。只替换 JAR、仍保留 JSON 里的旧路径时，启动会报 `NoSuchFileException: fw_config/forwarding/tls/response.p12`。改完后重新执行 `docker-compose up -d`。

## 配置 TLS 密码

把 [`.env.example`](cmd/docker/.env.example) 复制到部署目录，首次部署时执行 `cp .env.example .env`。编辑 `.env`，将两个 Demo 密码替换为对应 PKCS#12 文件的实际密码。

Compose 会从部署目录自动读取 `.env` 并把变量传给容器，不需要每次 `export`，也不需要修改 Dockerfile。不要提交实际使用的 `.env`；如果终端已导出同名变量，终端的值优先。

## 启动与查看日志

在 Linux 的部署目录执行：

```sh
docker-compose up -d
docker-compose logs -f tunnel-server
```

容器和 Java 日志均使用东八区（`Asia/Shanghai`，UTC+08:00）。`outputMode` 为 `logs` 时，同一份日志还会写到部署目录 `.logs/response-info.log`，ERROR 另写入 `.logs/response-error.log`。`silent` 不写 info 日志，ERROR 仍写入 `.logs/response-error.log`。更新 Compose 配置后重新执行 `docker-compose up -d`，可用 `docker-compose exec tunnel-server date +%z` 确认容器输出 `+0800`。

`docker-compose ps` 中的容器名为 `port-forwarder-tunnel-server`，可在 `docker-compose.yml` 的 `container_name` 中修改。镜像仍是 `eclipse-temurin:21-jre`。服务名仍是 `tunnel-server`，`docker-compose logs -f tunnel-server` 不用改。

## 查看进程

在部署目录执行：

```sh
# 查看运行中的容器：NAME 为 port-forwarder-tunnel-server，STATUS 为 Up 表示在运行，PORTS 为端口映射
docker-compose ps

# 同时列出已退出的容器，STATUS 为 Exited (code) 时用 docker-compose logs tunnel-server 查看退出原因
docker-compose ps -a

# 查看 tunnel-server 容器内的进程，应能看到 java -Duser.timezone=Asia/Shanghai -jar tunnel-server.jar
docker-compose top tunnel-server
```

`ps`、`top`、`logs` 后面跟的是服务名 `tunnel-server`，不是容器名 `port-forwarder-tunnel-server`。

## 进入容器

容器必须已经在运行。在部署目录执行：

```sh
# 进入 tunnel-server 容器，工作目录是 /app
docker-compose exec tunnel-server bash
```

如果提示找不到 `bash`，改用：

```sh
docker-compose exec tunnel-server sh
```

也可以按容器名进入：

```sh
docker exec -it port-forwarder-tunnel-server bash
```

进入后可以查看容器内文件和进程，例如：

```sh
pwd
ls -l /app
ls -l /app/fw_config/tunnel
ps -ef
```

输入 `exit` 或按 `Ctrl+D` 离开容器。这只结束当前 shell，不会停止 `tunnel-server` 服务。

容器根文件系统是只读的，`tunnel-server.jar` 和证书目录也是只读挂载。`fw_config` 可写，供管理端改写 `req-tokens.json` 并落地 `token-metrics`。管理页地址是宿主机 `30011` 端口。改 `response.json`、证书或 JAR 后仍按下面的重启说明处理。容器未启动时，`exec` 会失败，先执行 `docker-compose up -d`。

## 重启

在部署目录执行，按修改内容选择命令：

```sh
# 只改了 fw_config/tunnel/response.json 或 req-tokens.json：重启容器，Java 启动时重新读取配置
docker-compose restart tunnel-server

# 改了 docker-compose.yml 或 .env（端口、密码、时区、容器名等）：按新配置重建容器
docker-compose up -d

# 替换了 tunnel-server.jar：强制重建容器
docker-compose up -d --force-recreate

# 完全停止后再启动
docker-compose down
docker-compose up -d
```

`docker-compose restart` 不会读取新的 Compose 配置，改了 `docker-compose.yml` 或 `.env` 后要用 `docker-compose up -d`。`tunnel-server.jar` 是单文件挂载，用 `mv` 或先写临时文件再改名的方式替换后，容器内可能仍是旧文件，所以要加 `--force-recreate`。

重启 Linux 上的 Docker 服务本身：`sudo systemctl restart docker`。当前 `docker-compose.yml` 未配置 `restart:` 策略，Docker 或服务器重启后需回到部署目录再执行 `docker-compose up -d`。需要自动启动时，在 `tunnel-server` 服务下加 `restart: unless-stopped`。

停止服务：`docker-compose down`。

`request.json` 的 `host` 填 Docker 宿主机上可访问的地址和端口（默认 `8282`），地址要匹配 tunnel-server 证书的 SAN。若只改宿主机端口，例如改为 `18282`，把 Compose 映射改为 `"18282:8282"`，容器内的 `port` 不变。

转发目标地址从容器内访问。`127.0.0.1` 指向容器自身。如果目标服务运行在 Linux 宿主机上，把 tunnel-client 中对应的目标地址改为容器可达的宿主机 IP，并让目标服务监听该地址。若目标只监听 `127.0.0.1`，容器无法连上。
