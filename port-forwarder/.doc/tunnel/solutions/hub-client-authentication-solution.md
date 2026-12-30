# tunnel-server 客户端身份验证修复方案

对应问题：[安全问题记录 §1：tunnel-server 不验证客户端身份](../security-issues.md)。状态：已实现，默认启用，启用时需为两端提供证书。

## 方案：只在 tunnel-client → tunnel-server 链路启用双向 TLS

使用 Java 21 JSSE 的 TLS 1.3 双向认证（mTLS）。tunnel-server 验证 tunnel-client 的客户端证书，tunnel-client 验证 tunnel-server 的服务端证书及地址。只有握手成功后，tunnel-server 才读取转发请求或建立目标连接。`Message.checkKey()` 可保留为现有帧格式校验，不作为身份认证。

受信客户端仍可自行指定 tunnel-server 可达的目标，不增加目标白名单，也不按客户端限制目标地址或端口。客户端 → tunnel-client 和 tunnel-server → 目标两段保持现状。本次可将现有应用帧原样放入 TLS 通道，移除内层自定义 RSA/AES 是后续独立改动。

## 实现落点

1. **tunnel-server 监听**：`tunnel-server/AppLoader` 从 `response.json` 读取配置。默认使用 `ForwardingTransport` 的 TLS 监听，绑定配置指定的接口，要求 TLS 1.3 和客户端证书（`setNeedClientAuth(true)`）。启用时，TLS 配置缺失、密钥库打不开或信任配置不可用都会阻止启动。
2. **握手时机**：`ForwardingTransport` 继续由 accept 线程接收连接并申请现有会话配额。在会话的虚拟线程里显式调用 `startHandshake()`，在它成功前不创建转发 reader、不解析应用帧、不调用目标连接。为握手设置独立时限，超时主动关闭 socket；成功后应用现有的 `timeOut` 读取策略。失败统一走会话清理路径，释放 socket 和配额，不能阻塞 accept 线程。
3. **tunnel-client 到 tunnel-server 的连接**：在 `tunnel-client/ServerReader` 建立 tunnel-server 通道的地方选择 TLS 出站方式，tunnel-server → 目标的 `Session.connect` 仍使用普通 TCP。设定独立建连及握手时限，校验服务端证书链，并启用端点身份校验（JSSE `setEndpointIdentificationAlgorithm("HTTPS")`，仅校验身份，不改变应用协议）。证书的 SAN 必须匹配 `request.json` 中用于连接的 tunnel-server 主机名或 IP。TLS 握手成功后才交付 writer 并发送首帧；失败关闭会话，不降级。

## 配置与上线

- **tunnel-server**：保留 `port`，新增显式 `bindAddress`；TLS 配置包含 tunnel-server 证书及私钥、专用于签发受信 tunnel-client 证书的信任根、握手时限。
- **tunnel-client**：保留连接 tunnel-server 的 `host` 与原有 `dict`；TLS 配置包含本实例的证书及私钥、用于校验 tunnel-server 证书的信任根、建连及握手时限。
- 每个 tunnel-client 实例使用独立证书和私钥。通过部署环境提供密钥库和密码，不把私钥或密码提交到 Git，也不记录到日志。不要让 tunnel-server 默认信任系统公共 CA。
- 两端通过 `tls.enabled` 选择同一种模式。默认启用 mTLS；只有 `legacy-v1` 支持显式设置为 `false` 后使用原有 TCP 转发。仓库示例使用 `tls-v2`，必须启用 mTLS。不会在同一端口自动识别或回退到另一种模式。
- 具体 PKCS#12 字段和密码环境变量见 [配置说明](../configuration.md#tunnel-server-双向-tls)及仓库中的两端配置示例。

## 验收

在 mTLS 模式下，使用本地目标服务统计实际收到的连接，避免只检查客户端是否报错。

- 受信 tunnel-client 能转发到未预先登记的本地测试目标，双向数据保持一致。
- 无客户端证书、证书不受信、明文连接或握手超时：目标服务收到的连接数必须为 **0**。
- tunnel-server 证书不受信或证书地址不匹配：tunnel-client 拒绝连接，不发送转发首帧，也不尝试普通 TCP。
- 连续握手失败后，socket 和会话配额能回收，后续受信客户端仍能正常连接；tunnel-server 只监听配置指定的接口。
- 缺少必需的 TLS 配置时启动失败，不暴露旧入口。新增的握手失败日志只记录连接标识和错误类别，不包含密钥或业务载荷；现有转发日志的整改另见安全问题记录。
