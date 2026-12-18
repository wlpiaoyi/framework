# port-forwarder 配置

两个进程各自从工作目录读取配置。可以从仓库根目录启动两个 JAR，也可以为它们使用不同的工作目录。

- **request** 读取 `fw_config/forwarding/request.json`：`host` 是要连接的 response 地址（`主机:端口`），`dict` 定义本地监听端口和对应目标，`publicKey` 指向公钥文件。
- **response** 读取 `fw_config/forwarding/response.json`：`port` 是监听端口，取值 `1–65535`；`privateKey` 指向私钥文件。监听地址行为不变，默认在所有本地地址上监听，不读取 `host` 或 `dict`。

两个文件都可独立设置 `logEnabled`、`timeOut`（入站读取超时，单位秒）、`maxConcurrentSessions` 和 `maxOutboundSockets`。配置及其中的相对密钥路径都以进程工作目录为基准。

升级旧部署时，将原 `config.json` 里的 `host`、`dict` 和 `publicKey` 迁到 request；取原 `host` 的端口作为 response 的 `port`，并将 `privateKey` 迁到 response。其余通用参数按需分别保留。新版不再读取 `config.json`；各端只需部署自己的配置和密钥文件。

## 按文件拆分 request 转发端口

在 `request.json` 的 `dict` 下用 `include` 列出一个或多个文件，例如 `"include": ["PJ.request.json", "other.request.json"]`。

- 被引用文件直接用监听端口作为顶层键，结构与 `PJ.request.json` 相同，不需要再包一层 `dict`；也可以在顶层继续写 `include`。
- 相对路径以写出该 `include` 的文件所在目录为基准。request 启动时合并内联端口和所有引用文件，`include` 本身不会成为监听项。重复引用同一文件只加载一次。
- 不同配置项使用同一个监听端口、文件缺失、配置格式有误或循环引用时，request 会在开始监听前报错。部署时需一并复制引用文件；response 不处理这些引用。
