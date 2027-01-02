# lanproxy 端口方向安全问题

复核日期：2027-01-02。范围：`proxy-server` 接入端口、映射端口、管理端口，`proxy-client` 出站拨号，以及仓库中的 `fw_config/lanproxy/` 示例。结论来自源码和配置；未检查实际部署机的防火墙、证书权限或公网扫描结果。

**结论：** 客户端只主动外连、管理台示例绑回环地址，这两处方向是对的。映射口跟随 `bindAddress` 做透明 TCP 转发，用户侧没有认证；客户端按服务器下发的目标拨号，本地不能改。映射口一旦对非预期网络开放，内网服务会按原样出现在该地址上。

**设计约定：** 映射只在服务器维护。`proxy-client` 不保存映射表，内网目标由服务器按次下发。该约定成立的前提是：管理台和客户端 token 受控，且映射口只对预期用户开放。

对照资料：

- [CISA Internet Exposure Reduction Guidance](https://www.cisa.gov/resources-tools/resources/exposure-reduction)（2026-08-21）
- [NIST SP 800-41 Rev.1](https://nvlpubs.nist.gov/nistpubs/legacy/sp/nistspecialpublication800-41r1.pdf)
- [FRP：TCP 代理会绕过前置认证](https://github.com/fatedier/frp/issues/5037)
- [frp proxyBindAddr](https://gofrp.org/en/docs/reference/server-configures/)
- [OWASP SSRF Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html)
- [MITRE ATT&CK T1090 Proxy](https://attack.mitre.org/techniques/T1090/)、[T1572 Protocol Tunneling](https://attack.mitre.org/techniques/T1572/)

## 1. 高：映射口跟随 bindAddress，且用户连接无认证

- `MappingPortManager.bind()` 使用 `server.json` 的 `bindAddress` 和映射的 `inetPort`。
- 当前示例 `bindAddress` 为 `0.0.0.0`。`office-a` 映射端口为 `8080`。
- 用户连上映射口后，服务器做配额检查，然后通知对应客户端去连 `lanHost:lanPort`。映射口不校验用户身份，也不附加业务认证。
- 技术文档写明：转发任意 TCP 上层协议，不解析业务内容。

**影响：** 这与 FRP 维护者对 TCP 代理的说明一致：映射口一旦可达，就会绕过前面的 HTTPS 或 Basic Auth。后端若没有自己的强认证，等于把内网服务直接放到该绑定地址上。当前示例把 `8080` 转到局域网地址的 `16522`。若该目标实际是远程登录或其他管理服务，暴露面会落到 CISA 要求重点核查的那一类端口上。

**整改：** 映射口若不是要直接公开的服务，单独绑定回环地址或受控网卡，或用防火墙限制来源。需要统一加认证时，把映射口收到本机，再由反向代理对外提供入口。SSH、数据库、缓存不要直接映射到对不可信网络开放的端口。不要把“映射口能连上”当成“服务已经有访问控制”。客户端 token 不保护映射口，详见 [令牌作用范围](token-scope.md)。公网扫描见 [公网端口扫描评估](public-scan.md)。

## 2. 高：proxy-client 按 CONNECT 目标拨号，本地不能覆盖

- `ControlClient.openSession()` 解析服务器下发的 `lanHost`、`lanPort` 后立即连接。
- 技术文档写明：客户端没有本地映射表可查，也不能用本地配置覆盖服务器下发的目标。
- `ConnectTarget` 只检查主机名非空、端口在 `1–65535`。
- 管理接口保存 `lanHost` 时只检查非空和长度，不限制必须是内网地址。

**影响：** 管理台、服务器进程或客户端 token 失守后，`proxy-client` 会变成其所在内网的拨号点，可转向该主机路由可达的其他服务。OWASP 把这种由对端指定目标的出站视为需要允许列表的能力。

**整改：** 保护管理台、客户端 token 和 `clients` 目录。在 `proxy-client` 所在主机上限制它能访问的内网地址和端口。若后续增加本地允许列表，应以客户端侧校验为准，避免只信任服务器下发值。

## 3. 中：接入端口 4900 不要求客户端证书

- `ServerTls` 创建监听时 `setNeedClientAuth(false)`。注释写明首期不做客户端证书认证，身份放在握手后的 `AUTH` 帧。
- 当前示例接入端口绑 `0.0.0.0:4900`。
- `proxy-client` 会校验服务器证书、SAN 和 ALPN `lanproxy/1`。这一侧认证的是服务器，不是客户端主机。

**影响：** 能完成 TLS 握手的一方都可以尝试提交 `clientId` 和 token。token 成为唯一客户端身份。接入端口对绑定地址上的所有来源开放握手。

**整改：** 用防火墙限制 `4900` 的来源。token 使用足够长的随机值，泄露后立即轮换。需要更强的主机身份时，再评估客户端证书；在此之前不要把 token 当成可以公开分发的配置。

## 4. 中：映射口、接入端口与管理口的绑定策略不一致

- 接入端口和映射端口共用 `bindAddress`。
- 管理口单独使用 `admin.bindAddress`，示例为 `127.0.0.1:8090`。这一处默认方向正确。
- Docker Compose 使用 `network_mode: host`。管理台新增或修改 `inetPort` 后，对应端口立即出现在宿主机上。
- 管理台是 HTTP。登录没有失败锁定。Cookie 带 `HttpOnly` 和 `SameSite=Strict`，没有 `Secure`。

**影响：** 客户端接入通常需要对外，映射口是否对外取决于业务。两者绑在同一个 `bindAddress` 上，部署方很难只开放接入、把映射口收回本机。host 网络下，改一条映射就会立刻扩大宿主机监听面。

**整改：** 映射口使用独立绑定地址，默认不要跟随接入端口的 `0.0.0.0`。管理台保持回环绑定；改到非本机地址时限制来源并更换口令。host 网络部署要同步主机防火墙，不能只改容器配置。

## 5. 中：首尾两跳是明文

- `proxy-client` 与 `proxy-server` 之间走 TLS 1.3。
- 外部用户到映射口、`proxy-client` 到内网目标仍是普通 TCP。

**影响：** 映射口若对公网或访客网络开放，用户到服务器这一段可被窃听。内网段的保密取决于内网本身。中间 TLS 不能覆盖这两段。

**整改：** 对公网用户提供入口时，由业务协议或前置反向代理提供 TLS 和认证。内网目标继续放在隔离网段。不要假设穿透隧道已经提供端到端保密。

## 6. 中：反向穿透会被看成出站回连

- 合法用途是内网 `proxy-client` 主动连接公网 `proxy-server`，再把映射口流量送回内网。
- MITRE ATT&CK 把反向代理和协议隧道列为 T1090、T1572。CISA 红队案例也记录过用出站隧道进入隔离网段。

**影响：** 内网主机向 `4900` 维持长连接、公网侧突然出现新的映射口，都是这类通道的外观。缺少进程和目标基线时，运维穿透与未授权回连难以区分。

**整改：** 固定 `proxy-client` 的安装位置、服务器地址和允许映射的内网目标。监控异常新增监听、异常出站长连接，以及管理台对映射的变更。

## 7. 方向上已经收住的部分

- `proxy-client` 不在内网侧为控制通道打开入站口。
- 管理台示例绑 `127.0.0.1`。
- 接入连接先完成 TLS 1.3 和 ALPN，再进入 `AUTH` 或数据配对。
- 会话配额满额时立即拒绝新连接。配额不能替代来源限制。

## 8. 部署时的检查

1. 每个 `inetPort` 都已确认是否必须对当前绑定地址上的网络开放。
2. SSH、数据库、缓存等管理或数据口没有被直接映射到不可信网络。
3. `4900` 的来源已限制；客户端 token 已更换为部署专用值。
4. 管理台仍只在回环或管理网可达。
5. `proxy-client` 主机的出站目标已按实际内网服务收敛。
6. host 网络或端口映射与 `server.json`、防火墙规则一致。

相关文档：[技术文档](../technical.md)、[管理接口](../admin-api.md)、[Docker Compose 启动 proxy-server](../proxy-server-docker-compose.md)。
