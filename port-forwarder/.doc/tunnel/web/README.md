# tunnel-server Web 管理端

本目录存放 `tunnel-server` Web 管理端的文档。管理端用于登录后维护客户端令牌，并查看各令牌的连接情况、流量统计、握手历史和连接占用。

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

当前状态：已实现。打开 `http://127.0.0.1:30011/` 登录后维护令牌、查看连接、流量、握手历史和连接占用。页面支持中英文、深色模式、毛玻璃和 `response.json` 中的背景图。实现以这三份文档为准。
