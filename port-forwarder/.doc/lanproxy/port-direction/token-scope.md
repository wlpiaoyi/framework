# lanproxy 令牌作用范围

记录日期：2027-01-02。对应问题：[端口方向安全问题 §1](issues.md#1-高映射口跟随-bindaddress且用户连接无认证)、[§3](issues.md#3-中接入端口-4900-不要求客户端证书)。

## 结论

客户端 token 保护的是 `proxy-client` → `proxy-server` 的控制连接和数据连接。外部用户连映射口时不携带 token，服务器也不要求用户出示 token。

因此，token 能阻止未登记的客户端上线，不能阻止已经能访问映射口的人去连接被映射的内网服务。

## 两段连接分别校验什么

```text
外部用户 --明文 TCP，无 token--> proxy-server 映射口
                                      |
                         服务器通知对应客户端
                                      |
内网 proxy-client --TLS + token--> proxy-server 接入端口
                                      |
                                 TCP --> 内网真实服务
```

| 路段 | 是否携带 token | 校验位置 |
|---|---|---|
| 外部用户 → 映射口 `inetPort` | 否 | 无用户认证 |
| `proxy-client` → `proxy-server:4900` 控制连接 | 是，`AUTH` 载荷为 token 明文 | `ClientAcceptServer.handleControl()`，比对 `tokenHash` |
| `proxy-client` → `proxy-server:4900` 数据连接 | 是，`CONNECT` 载荷为同一 token | `ClientAcceptServer.handleData()` |
| `proxy-client` → 内网目标 | 否 | 无 |

接入端口是单向 TLS：服务器出示证书，客户端校验证书和 SAN。服务器不要求客户端证书。客户端身份以 token 为准。

## 和信任模型的关系

若 `proxy-client` 只给信任的人使用，token 和客户端配置仍须保密。token 泄露后，持有者可以冒充该客户端上线。

映射口是给外部用户用的入口。用户侧没有 token，安全取决于：映射口对谁开放，以及内网服务自己有没有认证。公网扫描评估见 [公网端口扫描评估](public-scan.md)。
