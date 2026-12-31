# tunnel-server Web 管理端

本目录存放 `tunnel-server` Web 管理端的文档。管理端用于登录后维护客户端令牌，并查看各令牌的连接情况和流量统计。

- [需求文档](requirements.md)
- [技术文档](technical.md)
- [管理接口](admin-api.md)

管理端配置写在 `fw_config/tunnel/response.json` 的 `web-management` 中：

```json
"web-management": {
  "enabled": true,
  "port": 30011,
  "username": "admin",
  "password": "admin"
}
```

当前状态：需求、技术文档和管理接口已写出，尚未编码。实现以这三份文档为准。
