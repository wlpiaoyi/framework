# tunnel 令牌作用范围

记录日期：2027-01-02。对应问题：[端口方向安全问题 §1](issues.md#1-高tunnel-client-本地口绑定全部网卡且入站无认证)。实现约定见 [客户端令牌校验](../client-token-auth.md)。

## 结论

`tunnel-server` 对每一条请求帧都校验 `req-token`。这一层保护的是 `tunnel-client` → `tunnel-server` 隧道，不保护连到 `tunnel-client` 本地口的调用方。

本地口入站没有令牌，也没有其他认证。能连上本地口的一方，不需要知道令牌。`tunnel-client` 会从本机 `request.json` 取出令牌，写入随后发出的每一帧。服务端看到的是一台已经通过 mTLS 和令牌的受信客户端。

## 两段连接分别校验什么

```text
调用方 --明文 TCP，无令牌--> tunnel-client 本地口
                                  |
                     本进程写入 req-token
                                  |
                             mTLS 隧道
                                  |
                             tunnel-server 每帧校验令牌
                                  |
                             TCP --> 目标服务
```

| 路段 | 是否携带令牌 | 校验位置 |
|---|---|---|
| 本地应用 / 其他主机 → `tunnel-client` 本地口 | 否 | 无 |
| `tunnel-client` → `tunnel-server` | 是，每帧都带 | `tunnel-server/ServerReader.acceptToken()` |
| `tunnel-server` → 真实目标 | 否 | 无 |

[客户端令牌校验](../client-token-auth.md) 写明：本地应用到 `tunnel-client`、以及 `tunnel-server` 到真实目标的两段 TCP 不携带令牌。令牌只出现在 `tunnel-client` → `tunnel-server` 的请求帧里。

## 代码依据

`tunnel-client` 收到本地数据后，直接填入本进程令牌和该监听口对应的目标：

- `tunnel-client/src/main/java/org/wlpiaoyi/framework/tunnel/client/ServerReader.java`：`message.setToken(ForwardingRequestTokens.clientToken())`
- `tunnel-server/src/main/java/org/wlpiaoyi/framework/tunnel/server/ServerReader.java`：解析帧后调用 `acceptToken()`，缺失、未登记、停用或中途换令牌时结束会话

因此：

- 未持有受信证书和合法令牌的一方，不能直接连接 `tunnel-server` 并让它转发。
- 已经能连上某台受信 `tunnel-client` 本地口的一方，可以借用该进程的证书和令牌。

## 和信任模型的关系

若 `tunnel-client` 只给信任的人使用，并且能保证其他人不会去连这些本地口，第 1 条里的局域网跳板风险可以接受。令牌仍然必要，它继续阻止未登记客户端直接打到 `tunnel-server`。

令牌不能替代本地口的绑定范围。本地口只给本机程序使用时，仍应只监听本机需要的地址。公网扫描是否构成威胁，见 [公网端口扫描评估](public-scan.md)。
