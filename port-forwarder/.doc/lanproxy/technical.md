# lanproxy 技术文档

本文给出在本仓库实现 [功能需求](requirements.md) 的技术方案。运行与开发基线是 **JDK 21**，管理界面使用 **HTML5 + CSS + 原生 JavaScript**。实现落在 `port-forwarder` 下，与现有正向隧道 `tunnel-client` / `tunnel-server` 并列，互不替换。

## 1. 目标与约束

### 1.1 要做成的系统

反向内网穿透：

```text
外部用户 --TCP--> proxy-server 映射端口
                      |
                 TLS 1.3 控制连接 / 数据连接
                      |
                 内网 proxy-client
                      |
                 TCP --> 内网真实服务
```

- 一台 `proxy-server` 接入多个 `proxy-client`
- 客户端和端口映射只在服务器 Web 管理界面维护
- 管理台为每个客户端发放连接 token，客户端凭 token 接入并完成校验
- 每个客户端在服务器上对应一份独立 JSON，便于大量客户端分别维护
- `proxy-client` 不保存、不同步、不编辑映射表
- 外部用户只连接服务器映射端口，不安装客户端
- 转发任意 TCP 上层协议，不解析业务内容

### 1.2 开发与运行基线

| 项目 | 约定 |
|---|---|
| JDK | 21。编译 `source` / `target` / `release` 均为 21 |
| 后端语言 | Java 21 |
| 管理界面 | HTML5、CSS、原生 JavaScript。页面由 `proxy-server` 以静态资源提供 |
| 构建 | Maven，沿用仓库父 POM `1.0.2-JDK21` |
| 日志 | SLF4J + Logback，与现有 `port-forwarder` 一致 |
| JSON | Gson，与现有 `utils` 一致 |
| 浏览器 | 支持 HTML5、`fetch`、ES Module 的现代浏览器 |

明确不采用：

- Java 7 / 8 语法与 API 下限
- Netty
- Node.js、npm、打包器、前端框架
- jQuery、Layui
- Log4j 1.x
- 以 `.properties` 作为主配置格式

JDK 21 直接使用的能力：虚拟线程、`java.net` 阻塞 Socket、`javax.net.ssl`、`com.sun.net.httpserver.HttpServer`、`java.nio.file`、`keytool`。

### 1.3 与现有 port-forwarder 的关系

| | 现有 tunnel | 本方案 lanproxy |
|---|---|---|
| 方向 | 正向：本地端口转到远端目标 | 反向：公网端口转到内网目标 |
| 入口 | `tunnel-client` 本地监听 | `proxy-server` 映射端口 |
| 配置 | 两端 JSON，重启生效 | 服务器 JSON + Web 热更新 |
| 管理界面 | 无，仅可选控制台面板 | HTML5 管理台 |

可复用的工程经验：TLS 1.3、PKCS#12、密码走环境变量、虚拟线程转发、连接配额、日志不落业务载荷。转发与接收的字节搬运方式参考现有 `tunnel-client` / `tunnel-server`：每条 socket 独立读循环，读到一块就写到配对端，隧道上先组帧再转发，阻塞写形成背压。传输层代码按反向模型重写，不为两种产品共用 `ForwardingTransport`。多客户端身份以服务器发放的 token 为准，不为每台客户端单独签发接入证书。

## 2. 模块划分

建议新增 Maven 模块，挂在 `port-forwarder` 聚合 POM 下：

```text
port-forwarder/
  proxy-protocol/     帧编解码、消息类型、心跳常量
  proxy-server/       接入、映射监听、热更新、管理 HTTP、静态页面
  proxy-client/       控制连接、重连、内网拨号、数据连接
  .doc/lanproxy/      需求与技术文档
```

`proxy-server` 与 `proxy-client` 依赖 `proxy-protocol` 和现有 `utils`。前端文件放在：

```text
proxy-server/src/main/resources/web/
  index.html
  app.html
  client.html
  css/app.css
  js/*.js
  i18n/zh-CN.json
  i18n/en.json
```

打包后这些文件进入服务器 JAR，由管理 HTTP 服务按路径输出。不单独做前端工程。

## 3. 进程与运行时模型

### 3.1 进程

- `proxy-server`：长期运行。监听客户端接入端口、各映射端口、管理端口。
- `proxy-client`：部署在内网。只主动外连，不对外提供映射端口。

两个进程都从工作目录读取配置。相对路径以进程工作目录为基准。

### 3.2 线程

与现有转发改造保持同一模型：

- 每个监听端口一条非守护平台线程执行 `accept()`
- 握手、读循环、写回、内网拨号放到虚拟线程
- 管理 HTTP 使用 JDK `HttpServer`，处理线程与转发线程隔离
- 入站会话数、出站连接数分别限额。满额立即关闭新连接，不在 accept 线程上排队等待

阻塞式 `InputStream` / `OutputStream` 继续使用。虚拟线程承担等待，不为此引入 NIO 框架。

用户连接、数据连接、内网连接各自一条读循环。控制连接单独维持，用户会话结束时控制连接继续保留。

### 3.3 连接配额

配置项：

- `maxConcurrentSessions`：服务器上的用户会话与客户端控制/数据连接合计上限，默认 128
- `maxOutboundSockets`：客户端到内网目标、以及数据连接的上限，默认与会话上限相同

超限时关闭新 socket，监听继续工作。

## 4. 配置

主配置改为 JSON。

### 4.1 服务器 `fw_config/lanproxy/server.json`

```json
{
  "bindAddress": "0.0.0.0",
  "port": 4900,
  "admin": {
    "bindAddress": "127.0.0.1",
    "port": 8090,
    "username": "admin",
    "passwordEnv": "LANPROXY_ADMIN_PASSWORD"
  },
  "tls": {
    "keyStore": "fw_config/lanproxy/tls/server.p12",
    "keyStorePasswordEnv": "LANPROXY_SERVER_KEYSTORE_PASSWORD",
    "handshakeTimeoutMillis": 5000
  },
  "background-img-dark": "fw_config/lanproxy/bg/Dark.jpg",
  "background-img-light": "fw_config/lanproxy/bg/Light.jpeg",
  "glass-clarity": 42,
  "dataFile": "fw_config/lanproxy/clients",
  "metricsFile": "fw_config/lanproxy/metrics",
  "maxConcurrentSessions": 128,
  "timeOut": 60
}
```

- `port`：客户端控制连接和数据连接的唯一接入端口
- 管理端口默认只绑 `127.0.0.1`。需要远程管理时再改 `admin.bindAddress`，并用防火墙限制来源
- 管理员密码、密钥库密码只保存环境变量名
- `background-img-dark`、`background-img-light` 可选。路径相对进程工作目录，且必须落在该目录内。对应主题下路径已配置并且图片文件存在时，登录页和管理台使用这张图作背景，卡片保持毛玻璃。深色模式用前者，浅色和普通模式用后者。支持 `jpg`、`jpeg`、`png`、`webp`、`gif`。某一主题的文件不存在时，该主题回退默认云母底
- `glass-clarity` 可选，取值 `0`–`100`，默认 `42`。数值越大毛玻璃越清晰、模糊越小；`0` 最朦胧，`100` 几乎不模糊
- `dataFile` 是目录，不是单个文件。目录里每个 JSON 对应一个客户端
- `metricsFile` 是统计落地目录，相对进程工作目录，且必须落在该目录内。目录不存在时启动会创建。每个映射端口在该目录下落地一份 `{port}.json`。Docker 部署要把该目录挂成可写。上一版若仍把 `metricsFile` 配成 `port-metrics.json`，启动时仍能读回该汇总文件，之后按端口分别落地
- 映射数据不写进 `server.json`
- 客户端的新增、修改、删除，以及映射维护，只通过 Web 管理界面完成，结果写入 `dataFile` 目录下对应的客户端 JSON

### 4.2 客户端 `fw_config/lanproxy/client.json`

```json
{
  "clientId": "office-a",
  "token": "由管理台发放的连接令牌",
  "serverHost": "proxy.example.com",
  "serverPort": 4900,
  "maxOutboundSockets": 128,
  "tls": {
    "trustStore": "fw_config/lanproxy/tls/client-trust.p12",
    "trustStorePasswordEnv": "LANPROXY_CLIENT_TRUSTSTORE_PASSWORD",
    "connectTimeoutMillis": 5000,
    "handshakeTimeoutMillis": 5000
  }
}
```

`client.json` 只保留接入服务器所需的 `clientId`、token、服务器地址和校验服务器证书用的信任库。这里不出现映射端口、内网主机或内网端口。token 由管理台发放后，由部署人员写入该客户端配置。`maxOutboundSockets` 可选，默认 128，限制到内网目标和数据连接的出站数量。

映射规则：

- 映射表只存在于 `proxy-server`
- 管理员只在 Web 管理界面维护映射
- `proxy-client` 启动时不读取映射，运行中不落盘映射，也不在本地提供映射编辑入口
- 服务器不向客户端推送整张映射表
- 外部用户连上某个映射端口后，服务器只把这一次会话需要的 `lanHost` 和 `lanPort` 放进 `CONNECT` 帧发给对应客户端
- 客户端仅按该次 `CONNECT` 去连内网，会话结束后不保留这条临时地址作为配置

### 4.3 客户端目录 `dataFile`

`dataFile` 指向一个目录。一台服务器有多少客户端，目录里就有多少份 JSON。服务器启动时扫描该目录下的 `*.json`，按文件加载，不把全部客户端写进一个大文件。

目录示例：

```text
fw_config/lanproxy/clients/
  office-a.json
  home-pc.json
  lab-nas.json
```

单份客户端文件只由服务器 Web 管理界面维护，例如 `office-a.json`：

```json
{
  "clientId": "office-a",
  "name": "办公室",
  "tokenHash": "服务器保存的 token 摘要",
  "mappings": [
    {
      "name": "内网站点",
      "inetPort": 18080,
      "lanHost": "127.0.0.1",
      "lanPort": 80,
      "enabled": true
    }
  ]
}
```

文件名与 `clientId` 一致，格式为 `{clientId}.json`。`clientId` 只允许字母、数字和连字符，避免路径穿越。

校验规则：

- `clientId` 全局唯一
- 每个客户端一份 token。服务器只保存摘要，不保存可直接拿去连接的明文 token
- `inetPort` 全局唯一，范围 `1–65535`
- `lanHost` 允许主机名、IPv4、IPv6
- `lanPort` 范围 `1–65535`
- `enabled` 可选，缺省为启用。停用后该对外端口立即停止监听，已有连接关闭，且不再提供穿透；端口仍被该映射占用
- 名称非空

写入某一客户端时，只改对应文件，先写临时文件再替换。删除客户端时删除对应 JSON。目录中出现无法解析、校验失败或 `clientId` 与文件名不一致的文件时，服务器拒绝启动或拒绝该次保存，并指出文件名。

## 5. 安全

原 lanproxy 用客户端明文密钥做身份，SSL 默认可选且不校验客户端证书。本方案把信任边界放在 `proxy-server` 的客户端接入端口。

### 5.1 客户端接入

多客户端时，接入身份以管理台发放的 token 为准。

- 只提供 TLS 1.3，不提供明文接入端口
- 客户端校验服务器证书及 SAN。通道加密后，再发送 token
- ALPN 固定为 `lanproxy/1`。协商失败立即关闭，不降级
- 服务器证书使用 PKCS#12，生成方式与现有 [tunnel mTLS 凭据](../tunnel/hub-mtls-credentials.md) 相同，可用同一 `keytool` 流程，换成 lanproxy 目录和别名
- 握手完成后再读取认证帧。认证帧携带 `clientId` 和 token
- 服务器按 `clientId` 找到对应 JSON，计算 token 摘要并与 `tokenHash` 比较。对不上、客户端不存在或文件已删除，立即关闭连接
- 同一 `clientId` 只保留一条控制连接。重复上线时关闭新连接，已在线连接保持不变
- 数据连接建立后也要带上同一 token 做校验，避免未授权连接冒充数据通道

### 5.2 token 发放

- 在管理台新增客户端时，服务器用 `SecureRandom` 生成足够长的 token，只在这一次响应里返回明文
- 管理员把 token 配到对应 `proxy-client` 的 `client.json`
- 列表和详情默认不回显完整 token
- 支持重新发放。新 token 生效后，旧 token 立即失效；若该客户端当前在线，关闭其控制连接和数据连接，迫使它用新 token 重连
- 删除客户端后，其 token 立即失效
- 日志不记录 token 明文或摘要

### 5.3 管理界面

- 默认 HTTP，仅本机访问
- 登录成功后发会话令牌，Cookie 设置 `HttpOnly`、`SameSite=Strict`
- 同一时刻只保留一个管理员会话
- 密码与客户端配置中的环境变量规则相同，仓库示例不提供可用的生产密码
- 静态资源路径拒绝 `..`

后续若管理端口必须对非本机开放，再为管理 HTTP 增加 TLS。首期不把管理台暴露到映射端口上。

### 5.4 其余链路

TLS 只保护 `proxy-client` 与 `proxy-server`。外部用户到映射端口、客户端到内网服务仍是原 TCP。日志只记录地址、端口、会话号、字节数和失败类别，不记录业务载荷、密码或私钥。

受信且已上线的客户端可以访问其映射里写下的内网目标。服务器不替客户端连接内网，因此目标白名单放在映射配置中：客户端只连接服务器下发、且来自该客户端映射的地址。

## 6. 应用协议

TLS 建立之后传输自定义二进制帧。帧格式在原 lanproxy 思路上收紧长度和字符集。

### 6.1 帧布局

```text
+--------+------+--------+--------+----------+---------+
| length | type | serial | uriLen | uri      | payload |
| 4B BE  | 1B   | 8B BE  | 2B BE  | UTF-8    | bytes   |
+--------+------+--------+--------+----------+---------+
```

- `length`：本字段之后的字节数
- `uri`：会话号、`clientId` 等短文本，最长 255 字节足够，长度字段用 2 字节避免原版 1 字节上限
- 单帧上限 1 MiB。更大的 TCP 读写拆成多帧
- 单次 socket 读取缓冲默认 32 KiB。读缓冲与帧上限分开：一次读通常封成一帧 `TRANSFER`；若一次读出的字节超过单帧可容纳的载荷，再拆成多帧
- 解码时先收齐 4 字节长度，再按声明长度收齐整帧，禁止用未收齐的头部计算载荷

### 6.2 消息类型

| 类型 | 值 | 方向 | 用途 |
|---|---|---|---|
| `AUTH` | `0x01` | 客户端 → 服务器 | 控制连接认证，`uri=clientId`，载荷为 token |
| `AUTH_OK` | `0x02` | 服务器 → 客户端 | 认证通过 |
| `CONNECT` | `0x03` | 双向 | 服务器通知客户端连内网；客户端在数据连接上回报配对，数据连接的 `CONNECT` 载荷带 token |
| `DISCONNECT` | `0x04` | 双向 | 结束一条用户会话 |
| `TRANSFER` | `0x05` | 双向 | 用户会话数据，`uri=sessionId` |
| `HEARTBEAT` | `0x07` | 双向 | 空闲保活 |

控制连接只走 `AUTH`、`AUTH_OK`、`CONNECT`、`DISCONNECT`、`HEARTBEAT`。数据连接在配对完成后主要走 `TRANSFER`、`DISCONNECT`、`HEARTBEAT`。

### 6.3 保活

- 写空闲 40 秒发送 `HEARTBEAT`，对端回以 `HEARTBEAT`
- 读空闲 60 秒关闭连接
- 客户端写空闲 30 秒，保证先于服务器读超时发出心跳
- 用户映射端口上的外部 TCP 连接使用独立空闲策略，默认 1200 秒无读写则关闭，避免泄漏

### 6.4 背压

任一端 socket 发送缓冲不可写时，暂停读取配对的另一端；恢复可写后再继续读。阻塞 `OutputStream.write` 作为基础背压：对端读得慢时，本端写会等待，对应读循环随之停下。用户连接或内网连接写不动时，暂停对应数据连接的读取，避免 `TRANSFER` 帧在内存中堆积。慢消费者不能把待发数据无限堆起来。

## 7. 转发流程

### 7.1 客户端上线

1. `proxy-client` 连接 `serverHost:serverPort`，完成 TLS 1.3 握手、校验服务器证书和 ALPN。
2. 发送 `AUTH`，带上 `clientId` 和管理台发放的 token。
3. 服务器读取对应客户端 JSON，校验 token 摘要，登记控制连接，返回 `AUTH_OK`。
4. 服务器按该客户端映射启动或保持对应 `inetPort` 监听。
5. 控制连接断开后，服务器关闭该客户端全部用户会话和映射关系中的活动连接；客户端关闭全部内网连接，并按退避重连。

重连间隔：1 秒起倍增，上限 60 秒，成功后回到 1 秒。

### 7.2 用户访问

1. 外部用户连接某个 `inetPort`。
2. 若该端口没有在线客户端，立即关闭。
3. 服务器生成 `sessionId`，暂停读取该用户连接，经控制连接发送 `CONNECT`，载荷为 `lanHost` 与 `lanPort`。载荷布局为 2 字节主机名长度、UTF-8 主机名、2 字节端口，避免按冒号拆 IPv6。
4. 客户端连接内网目标。失败则回 `DISCONNECT`，服务器关闭用户连接。
5. 客户端再建立一条到服务器的数据连接，发送 `CONNECT`，`uri=sessionId@clientId`，载荷带同一 token。服务器校验 token 后才配对。
6. 服务器把数据连接与用户连接配对，恢复读取用户连接。
7. 配对完成后，按第 7.4 节双向转发用户字节和内网回包。
8. 任一侧结束时先刷出已排队数据，再关闭配对连接，并发送 `DISCONNECT`。这样 HTTP/1.0 这类靠关闭连接表示结束的协议可以收完整响应。

同一映射端口允许多条用户会话。每条会话独立 `sessionId`、独立数据连接、独立内网连接。

### 7.3 数据连接

首期每条用户会话使用一条新的数据连接，语义与需求一致，实现也更直接。连接池上限 100 作为后续优化，不作为首期验收条件。若后续加池，归还前必须清除会话绑定，且 TLS 会话不得在不同 `sessionId` 之间串数据。

### 7.4 转发与接收

转发阶段从阶段 3 开始实现。字节搬运参考现有正向隧道，拓扑按反向模型重写。

#### 7.4.1 选定方案

采用 **阻塞 Socket + 虚拟线程 + 按块转发**：

- 每条用户连接、数据连接、内网连接各有一条读循环
- 每次从一端读出一块字节，写到该会话配对的另一端
- 经过 `proxy-client` 与 `proxy-server` 之间的 TLS 通道时，先封成或拆开 `TRANSFER` 帧
- 两端都不解析 HTTP、SSH 等业务协议
- 一次会话的传输总量不设上限。1G 这类大数据拆成多次读取、多帧 `TRANSFER` 连续转发，内存只保留当前读缓冲和当前帧

未采用的方案：

| 方案 | 原因 |
|---|---|
| 直接复用 `ForwardingTransport` | 现有 `Session` 把一条入站连接和它拉起的全部出站连接绑在一起，任一读任务结束就整组关闭。lanproxy 的控制连接必须跨用户会话存活；内网目标由客户端拨号，服务器不能自己去连 |
| Netty + `AUTO_READ` | 高并发和可写性回调更成熟，但本方案基线不用 Netty |
| Java NIO Selector | 默认连接配额较低，虚拟线程已经够用，回调模型更复杂 |
| 控制连接与数据连接合成一条 | 连接更少，但同一连接上的会话会互相堵住 |
| 配对后裸 TCP 直通 | 中间一跳是带帧的 TLS，必须先解帧，才能把原始字节写给用户或内网服务 |

#### 7.4.2 与正向隧道的对应关系

现有正向隧道的链路是：

```text
本地应用 → tunnel-client 监听端口 → mTLS 隧道 → tunnel-server → 真实目标
```

lanproxy 的链路是：

```text
外部用户 → proxy-server 映射端口 → TLS 数据连接 → proxy-client → 内网服务
```

可以沿用的搬运方式：

| 正向隧道做法 | lanproxy 落点 |
|---|---|
| 一条本地连接对应一个转发会话 | 一条用户连接对应一个 `sessionId` |
| 每个 socket 一条读循环 | 用户连接、数据连接、内网连接各自读循环 |
| 读到一块就写出 | 用户侧和内网侧写原始字节；隧道侧写 `TRANSFER` 帧 |
| 接收端先组齐完整帧再转发 | 数据连接上用现有帧解码器组帧 |
| 阻塞写形成背压 | 同样用阻塞写；写不动时暂停配对端读取 |
| 虚拟线程承载读循环和拨号 | 与第 3.2 节相同 |
| 连接数配额，满额拒绝新连接 | 与第 3.3 节相同 |

按反向模型改写的部分：

| 正向隧道 | lanproxy |
|---|---|
| 用户入口在 `tunnel-client` | 用户入口在 `proxy-server` 映射端口 |
| 请求帧携带目标 `host:port`，由 `tunnel-server` 拨号 | 服务器经控制连接下发本次 `lanHost:lanPort`，由 `proxy-client` 拨号 |
| 回程帧不带目标地址，靠回读任务绑定本地 writer | `TRANSFER` 的 `uri` 为 `sessionId`，靠会话表找到配对连接 |
| 一条隧道会话结束即关闭本地连接和目标连接 | 一条用户会话结束只关闭该会话的用户连接、数据连接、内网连接；控制连接保持 |
| 帧协议为 `RequestMessage` / `ResponseMessage` | 帧协议为 `AUTH` / `CONNECT` / `TRANSFER` / `DISCONNECT` / `HEARTBEAT` |

#### 7.4.3 发送

配对完成后，四个方向都按“读一块、写一块”处理。

**用户 → 内网**

1. `proxy-server` 从用户连接读出一块字节。配对完成前不读后续数据。
2. 把这块字节封成 `TRANSFER`，`uri=sessionId`，写入该会话的数据连接。
3. `proxy-client` 从数据连接收齐该帧，取出载荷，写入对应内网连接。

**内网 → 用户**

1. `proxy-client` 从内网连接读出一块字节。
2. 把这块字节封成 `TRANSFER`，`uri=sessionId`，写入该会话的数据连接。
3. `proxy-server` 从数据连接收齐该帧，取出载荷，写入对应的用户连接。

单次读取使用 32 KiB 缓冲。读到的字节数可以小于缓冲大小。读到 0 以外的有效字节就立即转发，不等待凑满缓冲，也不等待整次业务传输结束。

`TRANSFER` 只承载业务字节。会话建立、断开、心跳分别使用 `CONNECT`、`DISCONNECT`、`HEARTBEAT`。

#### 7.4.4 接收

用户连接和内网连接上收到的是原始 TCP 字节，读到后直接进入第 7.4.3 节的发送路径。

数据连接上收到的是 TLS 保护下的应用帧。TCP 和 TLS 的一次读取都可能只有半帧，也可能粘了多帧。接收端按下面顺序处理：

1. 先收齐 4 字节长度。
2. 再按声明长度收齐整帧。
3. 校验类型、序号、URI 长度和单帧上限。
4. 若为 `TRANSFER`，按 `sessionId` 找到配对连接，把载荷按到达顺序写出。
5. 同一次读取里若还有后续字节，继续组下一帧。
6. 半帧保留到下一次读取。
7. 长度非法、类型未知、URI 越界或找不到会话时，关闭该数据连接及其配对会话。

解析和写出只使用当前帧的有效范围。组帧缓冲在收齐并处理完一帧后复位，再消费同一次读取中的剩余字节。

#### 7.4.5 会话关闭

一条用户会话包含三条连接：用户连接、数据连接、内网连接。任一端读到 EOF、出错或主动断开时：

1. 停止该会话两端的继续读取。
2. 把已经收到、尚未写出的字节刷到对端。
3. 关闭这三条连接。
4. 向仍可达的一侧发送 `DISCONNECT`，`uri=sessionId`。
5. 释放该会话占用的配额。

控制连接在单条用户会话结束后继续保留。控制连接断开时，才关闭该客户端当前全部用户会话，并由客户端按退避重连。

现有正向隧道在任一读任务结束时立即关闭整组连接。lanproxy 在关闭前先刷出已排队数据，保证依赖连接关闭表示结束的协议能收完整响应。首期关闭整条 TCP 连接，不单独保留半关闭后的单向通道。

#### 7.4.6 大数据与超时

- 单帧上限限制的是一帧大小，不是一次会话能传的总量
- 传输过程中持续有读写时，用户连接的 1200 秒空闲计时重新开始
- 控制连接和数据连接靠心跳保活，避免传输间隙被读空闲断开
- 日志只记录会话号、方向和字节数，不记录业务载荷

## 8. 服务器内部结构

```text
proxy-server
  ServerApp                 入口，加载配置，启动各监听
  ClientAcceptServer        客户端 TLS 接入
  ControlSession            单个 clientId 的控制连接
  MappingPortManager        按 inetPort 启停监听、热更新
  UserSession               外部用户连接与配对状态
  ClientRegistry            在线控制连接、clientId 与 token 校验
  ConfigStore               扫描 dataFile 目录，按客户端读写各自 JSON
  AdminHttpServer           登录、配置、统计、静态资源
  PortMetrics               按映射端口累计流量和连接数，并按端口落地到 metricsFile 目录
```

`MappingPortManager` 在配置变更时：

- 为新增且已启用的端口启动监听
- 为已删除端口停止监听，并关闭该端口上的用户连接，同时丢掉该端口统计
- 停用映射时停止该端口监听，并关闭该端口上的用户连接；统计计数保留；再启用时重新监听并继续累计
- 内网目标变化时，关闭仍指向旧目标的用户连接
- 客户端被删除时，关闭其控制连接

这覆盖原实现里“删除映射后端口仍监听”的缺口。

## 9. 客户端内部结构

```text
proxy-client
  ClientApp                 入口，加载配置，维持控制连接
  ControlLoop               认证、收 CONNECT/DISCONNECT、心跳
  LanDialer                 按服务器下发地址连接内网
  DataSession               一条用户会话的数据连接与内网连接
  ReconnectPolicy           断线重连
```

客户端收到 `CONNECT` 后只连接该帧给出的 `lanHost:lanPort`。帧内容必须能解析出合法主机和端口，否则回 `DISCONNECT`。客户端没有本地映射表可查，也不能用本地配置覆盖服务器下发的目标。

## 10. 管理 HTTP 与前端

### 10.1 服务端

使用 `com.sun.net.httpserver.HttpsServer` 或 `HttpServer`：

- `GET` 返回 `web/` 下静态文件
- `/` 返回登录页 `index.html`
- `/app.html` 为登录后的管理台
- `/client.html?clientId=` 为单个客户端页面，列表里点「打开」进入该页
- 管理接口使用 `POST` + JSON

接口的类型、路径、参数和返回值以 [管理接口](admin-api.md) 为准。要点如下：

- 登录会话放在 `HttpOnly` Cookie 中，响应体不回传管理员会话令牌
- 客户端按 `dataFile` 目录维护，提供列表、详情、新增、改名、删除、重发 token
- 客户端列表、客户端详情中的映射、统计列表都分页。未传 `page`、`pageSize` 时分别为 1 和 15
- 映射按客户端单独新增、修改、删除，不再整表覆盖
- 新增客户端和重发 token 时，明文 token 只在当次响应返回一次
- 未登录返回 `40100`，前端回到 `/`
- 服务端做完整校验，不信任浏览器传来的唯一性

### 10.2 前端

页面是静态 HTML5，交互全部由原生 JavaScript 完成：

- `index.html`：登录表单
- `app.html`：顶部导航 + 下方内容区，布局与 tunnel-server 管理台一致
- `client.html`：单个客户端的映射维护页，同样使用顶部导航
- `js/api.js`：`fetch` 调用上述接口，统一处理 `40100`
- `js/i18n.js`：按 `navigator.language` 加载 `zh-CN` 或 `en`，默认英文
- `js/clients.js`、`js/mappings.js`、`js/metrics.js`：列表与表单
- 随机 `clientId` 使用便于做文件名的短标识，也可由管理员填写
- 新增客户端或重新发放 token 后，页面只展示一次明文 token，并提示写入该客户端的 `client.json`
- 删除前用 `confirm` 或页面内对话框确认
- 端口校验 `1–65535`
- 内网目标拆成主机和端口两个输入框，避免原版靠第一个冒号拆 IPv6 失败
- 统计页把字节格式化为 B / KB / MB
- 客户端列表、映射列表和统计列表默认每页 15 条，用上一页 / 下一页切换

不引入前端路由库。内容切换用显示隐藏或加载局部 HTML 片段。样式只用一份 `app.css`。默认跟随 Windows 10/11 的系统深浅色，页面上也可以改成浅色或深色。主题选择保存在 Cookie `lanproxy-theme` 中。

不再提供整表 JSON 编辑页。客户端很多时，按单个客户端文件维护。

## 11. 统计与日志

按映射端口在内存中累计：

- 流入字节、流出字节
- 读次数、写次数
- 当前连接数

停用映射不清理该端口统计。删除映射才丢掉对应计数。管理台统计页读取 `/metrics/get`，按端口分页展示。`/metrics/getandreset` 仍清零全部端口，再返回当前页。

### 11.1 统计落地

流量计数按端口落地到 `server.json` 的 `metricsFile` 目录，一个端口一份 `{port}.json`。启动和落地方向不要对调：

1. **启动**：只从该目录下的 `{port}.json` 读回上次落地的流量计数，装进内存。目录为空或文件不存在时从 0 开始。启动过程不改写这些文件。若目录里还有上一版的 `port-metrics.json`，也只读回，不在启动时拆分或改写。
2. **运行中**：新流量继续在读回的数字上累加。
3. **每天本地 0 点**：把当前流量计数按端口写入 `{port}.json`。
4. **关闭服务**：再按端口写入一次。
5. **管理台清零**：`/metrics/getandreset` 清零后立即按端口写入，避免下次启动把清零前的数字读回来。

停用映射保留该端口文件。删除映射后，下一次落地会去掉对应的 `{port}.json`。当前连接数不落地，重启后从 0 开始。单个端口落地文件示例，例如 `metrics/8080.json`：

```json
{
  "port": 8080,
  "clientId": "office-a",
  "readBytes": 1024,
  "wroteBytes": 2048,
  "readMsgs": 10,
  "wroteMsgs": 12,
  "savedAt": 1767110400000
}
```

落地文件里的计数写成 JSON 数字，不写成字符串。启动读取时数字和数字字符串都接受。启动后如果 `8080.json` 里已有计数，管理台应直接看到这些累计值，而不是从 0 重新计。

日志：

- 服务器：`.logs/lanproxy-server-info.log`、`.logs/lanproxy-server-error.log`
- 客户端：`.logs/lanproxy-client-info.log`、`.logs/lanproxy-client-error.log`
- 按天滚动，保留 60 天
- 默认 INFO。需要排查时再开 DEBUG，DEBUG 仍不输出载荷

## 12. 构建、启动与发布

开发环境：

- JDK 21
- Maven 3.9+
- 现代浏览器，用于管理台

构建：

```bash
mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package
```

启动时工作目录需要能读到 `fw_config/lanproxy/`。Windows、Linux 都直接 `java -jar`。本机可用 `.doc/lanproxy/cmd` 里的证书生成脚本和 PowerShell 启动脚本；Linux 上只部署 `proxy-server` 时可用同目录的 Docker Compose。

发布包建议：

```text
proxy-server/
  proxy-server.jar
  fw_config/lanproxy/server.json
  fw_config/lanproxy/clients/
  fw_config/lanproxy/metrics/
proxy-client/
  proxy-client.jar
  fw_config/lanproxy/client.json
```

服务器证书与密码不打进仓库。首次部署按文档用 `keytool` 生成服务器 PKCS#12，并设置对应环境变量。客户端 token 在管理台创建客户端后发放。

进程启动时先按端口读取 `metricsFile` 目录中的统计，再开始监听。进程退出时关闭监听、会话和管理 HTTP，并把当前流量计数按端口写回该目录。

## 13. 需求对照

| 需求组 | 技术落点 |
|---|---|
| 反向 TCP 转发 REQ-001～REQ-031 | 第 7 节流程。映射端口在服务器，内网由客户端拨号。收发按第 7.4 节按块转发 |
| 多客户端与重连 REQ-040～REQ-050 | 每客户端一份 JSON、管理台发放 token、`clientId` 唯一在线、退避重连 |
| 协议与保活 REQ-060～REQ-066 | 第 6 节帧格式、心跳、背压；接收组帧见第 7.4.4 节 |
| 传输加密 REQ-070～REQ-075 | 单一 TLS 1.3 端口保护通道，客户端校验服务器证书；身份用 token，不再并存明文口 |
| 运行配置 REQ-080～REQ-093 | 第 4 节 JSON。`dataFile` 为客户端目录 |
| 热更新 REQ-100～REQ-110 | 按客户端 JSON + `MappingPortManager`，删除端口时停止监听 |
| Web 管理 REQ-120～REQ-164 | JDK HttpServer + HTML5 页面。接口明细见 [管理接口](admin-api.md) |
| 部署 REQ-170～REQ-178 | Maven 打包，JDK 21 运行 |
| 其他平台客户端 REQ-180～REQ-182 | 首期不实现。协议稳定后再单独立项 |
| 高并发 REQ-190～REQ-193 | 虚拟线程、连接配额、管理端口与转发端口分离 |

相对原开源实现，本方案主动修正这些约束：

- 客户端接入强制 TLS 1.3，并用管理台发放的 token 校验身份，取消默认可选的明文口
- 管理台默认本机监听
- 内网目标支持主机名和 IPv6
- 删除映射后停止对应端口监听
- 不在仓库中提供可用的默认证书和密码

## 14. 实施顺序

实施按 [开发计划](development-plan.md) 分阶段进行。每一阶段结束后由你验证结果，确认通过后再进入下一阶段。

阶段划分：

1. 工程骨架与协议
2. TLS 接入与 token 校验
3. 单客户端单映射转发
4. 多会话、断线与重连
5. 多客户端与按文件存储
6. 管理接口
7. Web 管理台
8. 配额、日志与收尾验收

第 6 阶段之前，开发阶段可以暂时手写 `dataFile` 目录里的客户端 JSON 验证转发；客户端始终不保存映射。第 7 阶段完成后，客户端和映射的新增、修改、删除，以及 token 发放，只通过 Web 管理界面进行。

## 15. 首期不做

- UDP、按域名分流、80/443 复用
- 多管理员、多租户
- 管理台公网 HTTPS
- Go 客户端
- 数据连接池
- 把现有正向 `tunnel-*` 进程改造成反向穿透

这些都不阻塞第 1 到第 8 步的反向 TCP 穿透和管理台。
