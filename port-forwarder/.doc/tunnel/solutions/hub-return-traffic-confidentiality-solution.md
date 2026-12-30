# tunnel-server 回程流量保密修复方案

对应问题：[安全问题记录 §2：回程流量对持有公钥的一方不保密](../security-issues.md)。状态：已实现，需两端切换至 `tls-v2`。配置方式见 [tunnel-server 转发协议版本](../configuration.md#tunnel-server-转发协议版本)。

## 方案：由 TLS 1.3 保护双向流量，移除隧道内的自定义 RSA/AES

旧协议由 tunnel-server 用 RSA 私钥处理回程 AES 密钥，tunnel-client 用公钥恢复。公钥不是秘密，因此不能靠这层机制保障回程保密；加长 RSA 密钥也无法修正这个设计。

当前已经支持 [TLS 1.3 双向认证（mTLS）](hub-client-authentication-solution.md)。**只要两端启用 mTLS，且中间设备仅做 TCP 透传，tunnel-client ↔ tunnel-server 链路上的整个应用帧已经由 TLS 保护**，持有旧 RSA 公钥不足以读取这段链路上的回程流量。新方案移除内层加解密，使安全性明确依赖 TLS 会话密钥，不再依赖旧 `publicKey` / `privateKey`。`tls.enabled: false` 的旧模式不受此方案保护。

本方案只保护 tunnel-client ↔ tunnel-server。客户端 ↔ tunnel-client、tunnel-server ↔ 实际目标仍沿用原连接方式；受信客户端可继续自行指定目标，不新增目标白名单。

## 实现落点

1. **区分应用协议版本**。`wireProtocol` 为 `tls-v2` 时在 TLS 内传原始载荷，`legacy-v1` 则仍按旧方式加密帧载荷。未配置版本的旧部署保持 `legacy-v1`；要采用本方案，两端显式选择 `tls-v2`。选择 `tls-v2` 但关闭 TLS 时，启动直接失败。
2. **在握手中确认版本**。`tls-v2` 用 JSSE 的 ALPN 协商固定协议名 `port-forwarder/2`。`ForwardingTransport` 在 TLS 握手和身份验证成功后、创建转发 reader 或交付 writer 前检查协商结果。结果为空或不匹配就关闭会话、释放配额；不会猜格式或降级到旧协议或普通 TCP。
3. **保留组帧，取消载荷二次加密**。`RequestMessage` / `ResponseMessage` 保留现有长度字段、目标地址、空首帧语义、拆包逻辑和单帧上限。在 `tls-v2` 下，tunnel-client 的 `ServerReader` 将入站业务字节直接装帧，tunnel-server 的 `ServerReader` 解帧后直接写目标；回程由 tunnel-server 的 `ClientReader` 将目标返回的字节直接装帧，tunnel-client 的 `ClientReader` 解帧后原样回写。完整帧（包括地址、端口和载荷）都只写入已认证的 TLS socket。
4. **隔离旧密钥和日志**。`tls-v2` 不初始化 `SecurityUtils`，不读取 `publicKey`、`privateKey`；TLS 仍使用本端 PKCS#12 凭据和对端证书信任库。不能把原先的密文十六进制预览复用到新载荷上——新模式下它已是应用层明文；日志只保留连接标识、长度、协议版本和错误类别。

## 迁移与验收

- **部署**：两端先准备现有 mTLS 凭据，再协调切换到 `tls-v2`。需要滚动迁移时，可用独立的 mTLS 监听端口验证新链路，不在同一端口自动识别旧协议；迁移完成后关闭旧入口。显式保留的 `legacy-v1` 是兼容路径，不代表安全问题已在该路径修复。
- **原样转发**：使用本地目标验证双向回包，覆盖空首帧、目标先发数据、拆包和大于单帧的数据流。去掉旧 RSA 密钥文件后，`tls-v2` 仍能正常启动并传输。
- **失败行为**：覆盖一端为旧版、ALPN 不匹配、无可信证书以及 `tls-v2` 配合 `tls.enabled: false` 的情况。应在读取首个应用帧或建立目标连接前拒绝，不走旧协议，也不写出业务明文。
- **观测**：确认两端协商 TLS 1.3 和 `port-forwarder/2`，中间代理使用 TCP 透传，常规和 DEBUG 日志均不输出传输载荷或密钥。
