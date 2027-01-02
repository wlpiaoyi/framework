# lanproxy 需求文档

本目录根据本地仓库 `C:\Home\Developer\Java\lanproxy`（开源版 `0.1`）的源码、配置、Web 页面和 README，把当前产品能力整理成需求。文档描述的是 **lanproxy 已经提供或明确声明的功能**，供 `port-forwarder` 对照、借鉴或规划时使用。

## 范围

- 覆盖开源 Java 实现：`proxy-server`、`proxy-client`、`proxy-protocol`、`proxy-common`。
- README 中提到的运营版、个人升级版能力（多用户、自定义域名、证书自动续期、HTTP/HTTPS/SOCKS5 上网代理等）不在本仓库实现范围内，单独列为范围外。
- Go 客户端与本仓库协议兼容，需求只记录 README 声明的接入方式，不展开 Go 实现。

## 文档

- [功能需求](requirements.md)
- [技术文档](technical.md)
- [管理接口](admin-api.md)
- [开发计划](development-plan.md)
- [TLS 凭据](tls-credentials.md)
- [通讯端口方向安全问题](port-direction/README.md)
- 启动命令：[`tls.generate.bat`](cmd/tls.generate.bat)、[`server.start.ps1`](cmd/powershell/server.start.ps1)、[`client.start.ps1`](cmd/powershell/client.start.ps1)
- [Docker Compose 启动 proxy-server](proxy-server-docker-compose.md)

实现基线是 JDK 21，管理界面使用 HTML5 和原生 JavaScript。详见技术文档。

映射只在服务器 Web 管理界面维护。`proxy-client` 不保存映射表，内网目标由服务器在用户接入时按次下发。

服务器为每个客户端发放连接 token。`dataFile` 是目录，每个客户端一份 JSON。客户端连接时用该 token 做校验。

## 与 port-forwarder 的方向差异

lanproxy 是 **反向内网穿透**：

```text
公网用户 --TCP--> proxy-server 对外端口
                      |
                 控制连接 + 数据连接
                      |
                 内网 proxy-client
                      |
                 TCP --> 内网真实服务
```

当前 `port-forwarder` 是 **正向隧道转发**：

```text
本地应用 --TCP--> tunnel-client 本地端口
                      |
                 mTLS 隧道
                      |
                 tunnel-server
                      |
                 TCP --> 目标服务
```

对照需求时，先确认流量入口在公网侧还是本地侧，再决定哪些能力需要迁移。
