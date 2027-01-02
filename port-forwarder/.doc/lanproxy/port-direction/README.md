# lanproxy 通讯端口方向

本目录记录反向穿透在监听方向、映射口暴露和出站拨号上的安全问题。功能范围和实现约定仍以 [功能需求](../requirements.md)、[技术文档](../technical.md) 为准。

- [端口方向安全问题](issues.md)
- [令牌作用范围](token-scope.md)
- [公网端口扫描评估](public-scan.md)

核对日期：2027-01-02。范围是当前仓库源码和 `fw_config/lanproxy/` 示例配置。未验证实际部署防火墙、安全组或公网可达性。

## 流量方向

```text
外部用户 --明文 TCP--> proxy-server 映射端口
                              |
                    TLS 1.3 控制连接 / 数据连接
                              |
                         内网 proxy-client
                              |
                         明文 TCP --> 内网真实服务

管理员浏览器 --HTTP--> admin.bindAddress:admin.port
proxy-client --TLS--> bindAddress:port
```

`proxy-client` 只主动外连。映射口、接入端口和管理口的暴露范围由 `proxy-server` 的绑定地址和部署防火墙决定。
