# tunnel 通讯端口方向

本目录记录正向隧道在监听方向、入站暴露和出站拨号上的安全问题。协议加密、客户端证书和旧版 RSA 问题仍以 [安全问题记录](../security-issues.md) 为准。

- [端口方向安全问题](issues.md)
- [令牌作用范围](token-scope.md)
- [公网端口扫描评估](public-scan.md)
- [握手占用与配额防护方案](handshake-quota-solutions.md)

核对日期：2027-01-02。范围是当前仓库源码和 `fw_config/tunnel/` 示例配置。未验证实际部署防火墙、安全组或公网可达性。

## 流量方向

```text
本地应用 --明文 TCP--> tunnel-client 本地端口
                              |
                         mTLS 隧道
                              |
                         tunnel-server
                              |
                         明文 TCP --> 目标服务

管理员浏览器 --HTTP--> bindAddress:web-management.port
```

信任边界在 `tunnel-server` 入口。本地监听口本身不校验调用方。管理端口与隧道共用 `bindAddress`。
