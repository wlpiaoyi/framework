# port-forwarder 配置

两个进程各自从工作目录读取配置。可以从仓库根目录启动两个 JAR，也可以为它们使用不同的工作目录。

- **tunnel-client** 读取 `fw_config/tunnel/request.json`：`host` 是要连接的 tunnel-server 地址（`主机:端口`，IPv6 用 `[地址]:端口`），`dict` 定义本地监听端口和对应目标，`req-token` 是本进程的 `long` 令牌。旧协议使用 `publicKey` 指定帧加密的公钥文件。
- **tunnel-server** 读取 `fw_config/tunnel/response.json`：`bindAddress` 是必填的监听地址，`port` 取值 `1–65535`。客户端令牌名单单独放在 `fw_config/tunnel/req-tokens.json`。Web 管理端配置写在同一文件的 `web-management` 中。旧协议使用 `privateKey` 指定帧加密的私钥文件。示例只监听 `127.0.0.1`；跨主机部署时改为 tunnel-server 的实际监听地址。

两个文件都可独立设置 `outputMode`、`timeOut`（入站读取超时，单位秒）、`maxConcurrentSessions` 和 `maxOutboundSockets`。`tunnel-server` 还可设置 `maxPendingHandshakes`，限制尚未完成 TLS 握手的入站连接数；省略时取 `32`，若 `maxConcurrentSessions` 更小则取会话上限。显式配置时不能大于 `maxConcurrentSessions`。握手通过后才占用 `maxConcurrentSessions`。`tunnel-client` 不读取该字段。配置及其中的相对密钥路径都以进程工作目录为基准。

升级旧部署时，将原 `config.json` 里的 `host`、`dict` 迁到 tunnel-client，并将原 `host` 的端口用作 tunnel-server 的 `port`。其余通用参数按需分别保留。新版不再读取 `config.json`。不要迁移曾随仓库提供的 RSA 密钥；按下文切换到 `tls-v2`。

## 输出模式

- `"outputMode": "logs"`（默认）：按 Logback 配置输出日志，不显示监控面板。
- `"outputMode": "dashboard"`（仅 tunnel-client）：关闭正常日志，显示控制台转发监控面板；错误日志仍输出。
- `"outputMode": "silent"`：关闭正常日志，也不显示监控面板；错误日志仍输出。

未填写 `outputMode` 时默认使用 `logs`。旧字段 `logEnabled` 不再生效；原先设置为 `false` 的部署如需保持行为，请在 tunnel-client 显式设置 `outputMode` 为 `dashboard`，在 tunnel-server 设置为 `silent`。修改后重启对应进程。

`logs` 模式下，日志同时输出到控制台，并写入进程工作目录的 `.logs`：

- tunnel-client：`.logs/request-info.log` 默认记录 INFO 及以上，`.logs/request-error.log` 只记录 ERROR。
- tunnel-server：`.logs/response-info.log` 默认记录 INFO 及以上，`.logs/response-error.log` 只记录 ERROR。

日志按天滚动，保留 60 天。可用 JVM 参数 `-DLOG_PATH=目录` 改日志目录。`dashboard` 和 `silent` 不写 info 日志，ERROR 仍输出到控制台和对应的 error 日志。

### 转发 DEBUG 日志

在需要排查的进程配置顶层设置 `"outputMode": "logs"` 和 `"debugEnabled": true`，然后重启该进程。两端可以独立开启；`debugEnabled` 省略或设为 `false` 时关闭。该字段只接受 JSON 布尔值；`dashboard` 和 `silent` 仍只输出 ERROR。

DEBUG 同时写入控制台和对应的 `*-info.log`，记录 socket 两端地址、入站/出站方向、收发字节数、帧序号和长度，以及读结束与会话关闭原因。不记录业务载荷或凭据。排查 tunnel-client ↔ tunnel-server 时可用 `tunnel-client` 出站的 `local` / `remote` 与 tunnel-server 入站的 `remote` / `local` 对照；经过 NAT 或代理时需结合其连接记录，不能直接比较两端的 `clientId`。DEBUG 会逐次记录读写，排查结束后可设回 `false` 并重启。

## tunnel-server 双向 TLS

首次部署见 [tunnel-server 双向 TLS：生成证书和密码](hub-mtls-credentials.md)。

`request.json` 和 `response.json` 的 `tls.enabled` 为布尔值，默认 `true`。两端必须设成一致，修改后重启两端。启用时必须提供下面的 TLS 凭据；缺少配置或握手失败不会自动切回 TCP。

只有 `legacy-v1` 支持关闭 mTLS。确需兼容时，先在两端配置 `wireProtocol: legacy-v1` 和各自的配对 RSA 密钥路径，再将两个 `tls` 对象改为：

```json
"tls": { "enabled": false }
```

关闭后仍使用原有转发帧和 `publicKey` / `privateKey`，但 tunnel-server 不再做 mTLS 客户端证书校验，且仍按 `bindAddress` 监听。请求帧里的 `req-token` 仍须通过 `req-tokens.json` 校验。仅建议在受控网络中使用此模式。

启用时 `tls` 对象的其他字段：

- `keyStore`：包含本端私钥及证书链的 PKCS#12 文件。tunnel-server 证书需要匹配 tunnel-client 配置的 `host`（DNS 或 IP 的 SAN）；tunnel-client 证书用于客户端认证。
- `trustStore`：仅包含对端受信任证书或签发机构的 PKCS#12 文件。tunnel-server 一侧应使用专用于 tunnel-client 的信任根。
- `keyStorePasswordEnv` 和 `trustStorePasswordEnv`：保存对应密码的**环境变量名**。示例凭据路径在 Git 忽略的 `fw_config/tunnel/tls/` 下，仓库不提供可用的证书和密码。
- `handshakeTimeoutMillis`：两端均可选，默认 `5000`；`connectTimeoutMillis`：tunnel-client 连接 tunnel-server 时可选，默认 `5000`。均为正整数毫秒，与 `timeOut`（入站读取超时）独立。

默认启用时，TLS 配置缺失或无法初始化会阻止进程监听。TLS 只保护 tunnel-client ↔ tunnel-server；外部应用到 tunnel-client、tunnel-server 到实际目标仍用原有传输，不需要为目标登记白名单。详见 [tunnel-server 客户端身份验证修复方案](solutions/hub-client-authentication-solution.md)。

## tunnel-server 转发协议版本

`wireProtocol` 是 `request.json` 和 `response.json` 的顶层字段，与 `tls` 同级。仓库两份示例均显式配置 `tls-v2`；已有配置如果不填，仍按 `legacy-v1` 解析。

- 不填或填写 `"legacy-v1"`：必须自行配置配对的 `publicKey` / `privateKey`，仓库不再提供默认密钥，也不再提供旧的 RSA 生成入口。把私钥放在仅运行帐号可读的外部目录，或本地 Git 忽略的 `fw_config/tunnel/legacy-keys/`。不要使用仓库历史中的密钥。
- 填写 `"tls-v2"`：必须启用 TLS 1.3 双向认证，转发载荷仅由 TLS 加密，不读取旧的 `publicKey` / `privateKey`，可删除这两个旧配置项。TLS 的 PKCS#12 凭据和密码环境变量仍需保留。

切换时，在两个配置文件的顶层都添加 `"wireProtocol": "tls-v2"`，保留各自现有的 `tls` 对象及其凭据字段，并确认 `tls.enabled` 为 `true`（也可以省略 `enabled`，默认开启）。协调重启两端；只有协商出 `port-forwarder/2` 才会开始传输应用帧。版本不匹配会断开，`tls-v2` 加 `tls.enabled: false` 会阻止启动，均不会降级。详见 [tunnel-server 回程流量保密修复方案](solutions/hub-return-traffic-confidentiality-solution.md)。

如果部署曾使用仓库自带的 RSA 密钥，切换后停用旧部署并移除旧密钥文件。无法立即迁移的 `legacy-v1` 部署须同步更换 tunnel-server 私钥和所有 tunnel-client 的配对公钥。仅删除 Git 当前版本的文件不会让历史密钥失效。

## 客户端令牌

`tunnel-client` 发出的每一条请求帧都必须带 8 字节 `long` 令牌。`tunnel-server` 在连接目标前校验该令牌。令牌缺失、未登记或已停用时，拒绝该客户端的全部请求。

- 服务端名单：`fw_config/tunnel/req-tokens.json`，顶层是数组。每项包含 `name`、`enabled` 和 `token`。`token` 必须是 Java `long` 范围内的 JSON 整数。至少启用一条。
- 客户端：`request.json` 顶层 `req-token`，规则与服务端 `token` 相同。同一进程的所有本地端口共用这一条令牌。
- 手工修改名单或客户端令牌后重启对应进程。通过管理端保存的令牌变更立即生效。日志只记录客户端 `name` 和拒绝类别，不记录令牌数值。

字段约定、帧布局和验收见 [客户端令牌校验](client-token-auth.md)。管理端需求、实现方案和接口见 [Web 管理端文档](web/README.md)。

## Web 管理端

`tunnel-server` 的管理端配置写在 `response.json` 顶层的 `web-management` 对象中。仓库示例：

```json
"web-management": {
  "enabled": true,
  "port": 30011,
  "username": "admin",
  "password": "admin"
}
```

- `enabled`：`true` 启动管理端，`false` 不启动。省略整个 `web-management` 时也不启动。
- `port`：管理端口，取值 `1–65535`，不能与隧道 `port` 相同。示例隧道端口是 `30010`，管理端口是 `30011`。
- `username` / `password`：管理员登录名和密码。示例值 `admin` / `admin` 只用于本地演示。
- `metricsDir`：可选。统计落地目录，省略时使用 `fw_config/tunnel/token-metrics`。
- 管理端不单独配置绑定地址，与隧道共用 `bindAddress`。
- 顶层可选 `background-img-dark`、`background-img-light`：管理端深色、浅色背景图。路径相对进程工作目录。对应文件存在时，登录页和管理台使用该图，卡片保持毛玻璃。文件不存在时回退默认底。背景图在启动时读入并按内容生成缓存版本；更换图片后重启 `tunnel-server`。
- 顶层可选 `glass-clarity`：毛玻璃清晰度，`0–100`，省略时为 `42`。

修改 `web-management` 后重启 `tunnel-server`。`enabled` 为 `true` 时进程监听 `web-management.port`。通过管理端改令牌会立即写回 `req-tokens.json` 并热更新校验表；手工改该文件仍需重启。字段含义、实现方案和接口见 [Web 管理端文档](web/README.md)。

## 按文件拆分 tunnel-client 转发端口

在 `request.json` 的 `dict` 下用 `include` 列出一个或多个文件，例如 `"include": ["PJ.request.json", "other.request.json"]`。

- 被引用文件直接用监听端口作为顶层键，结构与 `PJ.request.json` 相同，不需要再包一层 `dict`；也可以在顶层继续写 `include`。
- 相对路径以写出该 `include` 的文件所在目录为基准。tunnel-client 启动时合并内联端口和所有引用文件，`include` 本身不会成为监听项。重复引用同一文件只加载一次。
- 不同配置项使用同一个监听端口、文件缺失、配置格式有误或循环引用时，tunnel-client 会在开始监听前报错。部署时需一并复制引用文件；tunnel-server 不处理这些引用。
