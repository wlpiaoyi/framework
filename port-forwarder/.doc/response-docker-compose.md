# 在 Linux 上用 Docker Compose 启动 response

这份配置只启动后端 `response`（Hub），容器执行 `java -jar response.jar`，不启动 `request`。部署机需要 Docker Engine 和 Docker Compose 插件（`docker compose`），不需要安装宿主机 Java。

## 准备文件

1. 在有 JDK 21 和 Maven 的构建机上，从仓库根目录执行 `mvn -pl port-forwarder/response -am package`。把 `port-forwarder/response/target/response-1.0.2-JDK21.jar` 复制到部署目录并改名为 `response.jar`。
2. 把 [docker-compose.yml](cmd/docker/docker-compose.yml) 和 `fw_config` 放到同一部署目录。部署 `fw_config/forwarding/response.json` 及其引用的 `response.p12`、`response-trust.p12`。已有的 PKCS#12 文件可直接在 Linux 上使用；[TLS 凭据生成指南](hub-mtls-credentials.md)中的命令是 PowerShell 示例，可以在另一台机器生成文件后再部署。
3. 把部署用的 `response.json` 中的 `bindAddress` 改为 `0.0.0.0`，让 Docker 映射的流量能到达容器内的服务；`port` 保持 `8282`，`wireProtocol` 保持 `tls-v2`，TLS 保持启用。

### 部署目录示例

使用示例 `response.json` 的默认证书路径时，宿主机目录如下：

```text
/opt/port-forwarder/
├── .env
├── docker-compose.yml
├── response.jar
└── fw_config/
    └── forwarding/
        ├── response.json
        └── tls/
            ├── response.p12
            └── response-trust.p12
```

`/opt/port-forwarder/` 可以换成其他目录，保持上述相对路径即可。启动前进入 `docker-compose.yml` 所在目录。

## 配置 TLS 密码

把 [`.env.example`](cmd/docker/.env.example) 复制到部署目录，首次部署时执行 `cp .env.example .env`。编辑 `.env`，将两个 Demo 密码替换为对应 PKCS#12 文件的实际密码。

Compose 会从部署目录自动读取 `.env` 并把变量传给容器，不需要每次 `export`，也不需要修改 Dockerfile。不要提交实际使用的 `.env`；如果终端已导出同名变量，终端的值优先。

## 启动与查看日志

在 Linux 的部署目录执行：

```sh
docker compose up -d
docker compose logs -f response
```

停止服务：`docker compose down`。

`request.json` 的 `host` 填 Docker 宿主机上可访问的地址和端口（默认 `8282`），地址要匹配 response 证书的 SAN。若只改宿主机端口，例如改为 `18282`，把 Compose 映射改为 `"18282:8282"`，容器内的 `port` 不变。

转发目标地址从容器内访问。`127.0.0.1` 指向容器自身。如果目标服务运行在 Linux 宿主机上，把 request 中对应的目标地址改为容器可达的宿主机 IP，并让目标服务监听该地址，而不是只监听 `127.0.0.1`。
