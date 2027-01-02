# tunnel 端口方向安全问题

复核日期：2027-01-02。范围：`tunnel-client` 本地监听、`tunnel-server` 隧道口与管理口、出站目标连接，以及仓库中的 `fw_config/tunnel/` 示例。结论来自源码和配置；未检查实际部署机的防火墙、证书权限或公网扫描结果。

**结论：** `tls-v2` 已经保护 `tunnel-client` 与 `tunnel-server` 之间的隧道，但端口方向仍有缺口。本地监听口对所有网卡开放且无入站认证；管理口跟随隧道绑定地址；服务端在身份通过后按帧内目标任意出站。公开指引把这类暴露视为长期攻击面。

**设计约定：** 受信客户端可自行指定转发目标，不设置目标白名单。该约定成立的前提是：只有受信进程能进入隧道，且本地监听口、管理口没有对非预期网络开放。

对照资料：

- [CISA Internet Exposure Reduction Guidance](https://www.cisa.gov/resources-tools/resources/exposure-reduction)（2026-08-21）
- [NIST SP 800-41 Rev.1](https://nvlpubs.nist.gov/nistpubs/legacy/sp/nistspecialpublication800-41r1.pdf)
- [OWASP SSRF Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html)
- [MITRE ATT&CK T1090 Proxy](https://attack.mitre.org/techniques/T1090/)、[T1572 Protocol Tunneling](https://attack.mitre.org/techniques/T1572/)

## 1. 高：tunnel-client 本地口绑定全部网卡，且入站无认证

- `tunnel-client/Server.java` 调用 `transport.listen(port, …)`。
- `utils.socket/ForwardingTransport.java` 把端口转成 `new InetSocketAddress(port)`。Java 在这种写法下监听通配地址，没有 `bindAddress` 可配。
- 本地口不校验来源，也不要求令牌。谁能连上该口，谁就能让本进程向 `tunnel-server` 建隧道。
- 当前 `request.json` 及其 `include` 文件把数据库、缓存、注册中心、SSH 等内网服务映射到本机端口。

**影响：** 若 `tunnel-client` 主机在办公网或无线网可达，同网段主机可以把这些本地口当成跳板，效果接近把内网服务二次发布。隧道中间段的 mTLS 挡不住这一侧。每帧令牌只校验 `tunnel-client` 到 `tunnel-server` 的隧道，不校验本地口调用方，详见 [令牌作用范围](token-scope.md)。

**整改：** 本地口只给本机使用时，监听 `127.0.0.1`；需要局域网访问时显式配置绑定地址，并用主机防火墙限制来源。不要默认通配监听。若客户端只给信任的人使用，且能保证其他人不会连接这些本地口，局域网跳板风险可以接受。公网扫描见 [公网端口扫描评估](public-scan.md)。

## 2. 高：tunnel-server 出站按帧内目标拨号

- `tunnel-server/ServerReader.java` 在 mTLS 和 `req-token` 通过后，使用请求帧中的 `host`、`port` 建立出站 TCP。
- 实现不限制目标地址或端口，这与上文设计约定一致。
- `RequestMessage` 只检查主机名字段和端口能否解析，不判断目标是否属于允许范围。

**影响：** 客户端证书、客户端主机或令牌失守后，持有者可以让 `tunnel-server` 连接它路由可达的地址，包括宿主机内网和其他容器网络。OWASP 把这种“入口可被非预期来源使用，且出站可到任意 host:port”的形态视为中继风险。这不是匿名开放代理：未通过 mTLS 和令牌的连接进不了转发。风险集中在凭据泄露之后。

**整改：** 不改变“受信客户端自选目标”时，重点保护客户端证书、私钥、令牌和客户端主机，并用防火墙限制 `tunnel-server` 能到达的网段。若后续改为限制目标，应使用允许列表，而不是只做黑名单。

## 3. 高：管理口与隧道口共用 bindAddress

- `WebManagementConfig` 从 `response.json` 顶层读取 `bindAddress`，管理端不能单独指定监听地址。
- 需求文档写明管理端口跟随 `bindAddress`。当前仓库示例是 `0.0.0.0`。
- Docker Compose 默认发布 `"30010:30010"` 和 `"30011:30011"`，宿主机所有接口都能到达。
- 管理台使用 HTTP。会话 Cookie 带 `HttpOnly` 和 `SameSite=Strict`，没有 `Secure`。示例用户名和口令写在配置文件中。

**影响：** 管理口一旦对非本机开放，扫描器可以持续尝试登录。登录成功后可以改令牌名单，从而改变谁能使用隧道。CISA 要求互联网可达服务改掉默认口令，并把管理入口放到受控网关之后。

**整改：** 管理口单独绑定回环地址或管理网地址。公网或不可信网络上不要把 `30011` 与隧道口一起发布。更换示例口令。需要跨主机管理时，用防火墙或反向代理限制来源。

## 4. 中：隧道口对绑定地址上的所有来源开放握手

- `tunnel-server` 已要求显式 `bindAddress`，`tls-v2` 在转发前做 mTLS。这一侧比旧版“任意 TCP 客户端即可出站”收敛。
- 当前示例 `bindAddress` 为 `0.0.0.0`，端口 `30010`。证书校验失败前，该口仍接受握手。
- `configuration.md` 写示例只监听 `127.0.0.1`，与当前仓库 `response.json` 不一致。

**影响：** 能访问该端口的主机都可以发起 TLS 握手。挡住未授权转发的是客户端证书和令牌，不是端口映射本身。绑定 `0.0.0.0` 不等于已经对公网开放，最终仍取决于主机防火墙和端口映射。

**整改：** 只允许已知 `tunnel-client` 来源访问 `30010`。本机联调时绑 `127.0.0.1`。同步修正文档中的示例地址，避免按文档部署时误判暴露范围。

## 5. 中：首尾两跳是明文

- `ForwardingTls` 写明：TLS 只保护 `tunnel-client` 与 `tunnel-server` 之间的链路。本地应用到 `tunnel-client`、`tunnel-server` 到真实目标仍用原来的 TCP。

**影响：** 本地监听口若对局域网开放，或 `tunnel-server` 到目标的路径可被窃听，业务内容以明文出现。中间隧道加密不能覆盖这两段。

**整改：** 把明文段限制在受信主机内部。本地口只绑回环；`tunnel-server` 到目标走已有的内网隔离。需要端到端保密时，由业务协议自己提供 TLS，不要假设隧道已经覆盖全程。

## 6. 中：正向隧道具备协议隧道和代理的方向能力

- 合法用途是把本地端口转到远端目标。同一方向能力在 MITRE ATT&CK 中对应 T1090 和 T1572：把内部服务转到另一侧，或把外部流量送进内部。

**影响：** 部署侧如果只看到“本机多了若干监听口”或“主机向 `30010` 维持长连接”，缺少进程、目标和来源基线时，很难区分运维隧道与未授权转发。

**整改：** 固定 `tunnel-client` 与 `tunnel-server` 的部署位置、监听口和允许来源。监控异常新增监听、异常出站目标和异常长连接。不要把隧道进程放到与业务无关的主机上。

## 7. 部署时的检查

1. `tunnel-client` 本地口的绑定范围与预期调用方一致。
2. `30010` 只对已知客户端来源开放，两端均为 `tls-v2`。
3. `30011` 不对不可信网络开放，示例口令已更换。
4. `tunnel-server` 出站网段已按实际目标收敛。
5. 客户端证书、令牌和私钥不放在可被非运行账号读取的位置。
6. 文档、Compose 和实际 `bindAddress` 使用同一套地址与端口。

相关文档：[配置说明](../configuration.md)、[安全问题记录](../security-issues.md)、[Docker Compose 启动 tunnel-server](../tunnel-server-docker-compose.md)。
