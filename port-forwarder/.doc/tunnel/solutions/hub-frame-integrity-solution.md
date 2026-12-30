# tunnel-server 加密强度与报文完整性修复方案

对应问题：[安全问题记录 §4：加密强度不足，报文缺少完整性保护](../security-issues.md#4-高加密强度不足报文缺少完整性保护)。状态：代码已支持，仓库示例已启用；实际部署是否切换需单独确认。

## 问题与方案

`legacy-v1` 使用 512 位 RSA 和 AES/ECB 处理帧载荷，没有认证标签。目标地址、端口、消息长度等字段也不在内层加密范围内。`Message.checkKey()` 只是格式校验，不含密钥，不能证明报文未被篡改。加长 RSA 密钥或只修改载荷加密，仍不能覆盖完整帧。

复用已实现的 `tls-v2`：将完整请求帧和响应帧放在 TLS 1.3 双向认证通道内，由 JDK JSSE 协商并使用 TLS 1.3 的认证加密（AEAD）。TLS 在交付应用数据前验证记录完整性，因此保护的不只是业务载荷，也包括一同传输的目标地址、端口、消息 ID 和长度。无需在应用帧中另加自定义 MAC 或二次加密，也无需配置自定义密码套件列表。

## 实现与边界

- **先认证，再转发。** `ForwardingTls` 只启用 TLS 1.3；tunnel-server 验证 tunnel-client 客户端证书，tunnel-client 验证 tunnel-server 证书及其 SAN。`ForwardingTransport` 在交付隧道读写接口前核验实际协商的 TLS 版本，并要求 `tls-v2` 的 ALPN 为 `port-forwarder/2`。认证或协议协商失败即关闭相应连接，不回退到旧协议或明文 TCP。
- **保留帧结构校验。** 长度、类型和边界等校验仍用于安全解析来自已认证对端的输入；TLS 的认证加密不能替代它们。保留现有最大帧长、拆包与粘包处理，以及合法空首帧触发目标建连的行为。`tls-v2` 不读取旧 `publicKey` / `privateKey`。
- **保护范围只到两端进程。** tunnel-client ↔ tunnel-server 之间的中间设备应做 TCP 透传，不终止该 TLS 会话。客户端 ↔ tunnel-client、tunnel-server ↔ 实际目标这两段不会自动获得加密。受信的 tunnel-client 仍可指定 tunnel-server 可达的目标，不增加目标白名单。

## 部署与验收

1. 在 `request.json` 和 `response.json` 顶层均设置 `"wireProtocol": "tls-v2"`，保留各自的 `tls` 凭据配置并确认 `tls.enabled` 为 `true`。部署新版 JAR 后协调重启两端。详见[配置说明](../configuration.md#tunnel-server-转发协议版本)和 [TLS 凭据生成指南](../hub-mtls-credentials.md)。
2. 用本地目标验证双向转发：覆盖空首帧、目标先发数据和跨帧传输。在双方的 DEBUG `tls-negotiated` 日志中确认 `tlsVersion=TLSv1.3`、`alpn=port-forwarder/2` 及实际协商的 AEAD 套件。该事件不记录载荷、凭据或密钥。
3. `ForwardingTlsTest` 验证 TLS 1.3 AEAD 协商和完整请求/响应帧传输，并覆盖 TLS 1.2、证书或 SAN 不匹配、ALPN 不一致和关闭 TLS 的拒绝行为。受损的 TLS 记录不得向应用交付其中的数据；该完整性检查由 JSSE 提供，握手和组帧测试不替代对 JSSE 的独立验证。
4. 确认所有 tunnel-client 切换后，关闭旧协议监听实例或入口。未配置 `wireProtocol` 的旧配置仍按 `legacy-v1` 解析：开启 mTLS 时外层 TLS 已保护传输，但旧内层算法仍在用；关闭 mTLS 时，本问题仍然存在。

相关方案：[tunnel-server 客户端身份验证](hub-client-authentication-solution.md)、[tunnel-server 回程流量保密](hub-return-traffic-confidentiality-solution.md)。
