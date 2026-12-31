# tunnel-server 客户端令牌校验

状态：**已实现**。本文约定在 `tunnel-server` 配置客户端令牌，并且 `tunnel-client` 发出的每一条转发请求都必须带上对应令牌。实现以本文为准。

相关文档：

- [配置说明](configuration.md)
- [安全问题记录](security-issues.md)
- [客户端身份验证（TLS 1.3 mTLS）](solutions/hub-client-authentication-solution.md)
- [Web 管理端需求](web/requirements.md)
- [Web 管理端技术文档](web/technical.md)
- [Web 管理接口](web/admin-api.md)

## 1. 目标

当前 `tls-v2` 用双向 TLS 证明对端持有受信证书。证书通过后，`tunnel-server` 直接按请求帧里的目标地址建连。本方案在证书校验之后再增加一层应用令牌：

- `tunnel-server` 从独立的 `req-tokens.json` 读取一组客户端令牌
- `tunnel-client` 在 `request.json` 配置自己持有的那一条令牌
- 每一条 `RequestMessage` 都必须带上该令牌
- 客户端令牌缺失或错误时，服务端拒绝该客户端的全部请求，不转发其中任何一帧

本地应用到 `tunnel-client`、以及 `tunnel-server` 到真实目标的两段 TCP 不携带令牌。令牌只出现在 `tunnel-client` → `tunnel-server` 的请求帧里。

令牌的类型固定为 Java `long`。帧内固定占用 8 字节，也就是一个 `long` 的宽度。

信任边界仍在 `tunnel-server` 入口。受信客户端继续自行指定目标，本方案不增加目标白名单。

## 2. 改造前

一条本地应用连接会让 `tunnel-client` 独占一条到 `tunnel-server` 的隧道。改造前该隧道上的每个请求帧布局为：

```text
[固定头 10B] [hostLen 2B] [host] [port 4B] [可选 dataLen 2B + data]
```

改造前 `tunnel-server/ServerReader` 在帧校验通过后立即 `getTargetWriter()`。空首帧也会建连。`Message.checkKey()` 只做格式校验，不能证明发送方身份。

请求帧里的 `port` 已按大端写入 4 字节。令牌沿用同一套整数编码，宽度改为 8 字节。

请求帧和响应帧共用 16 KiB 上限。手工修改 `req-tokens.json` 后仍要重启 `tunnel-server`。通过 Web 管理端保存的令牌变更会立即替换内存校验表。

## 3. 配置

### 3.1 tunnel-server：独立的 `req-tokens.json`

`req-tokens` 不写进 `response.json`。`tunnel-server` 启动时另外读取：

`fw_config/tunnel/req-tokens.json`

路径相对进程工作目录，与 `response.json` 相同。文件内容就是令牌数组，每一项对应一个可接入的 `tunnel-client`：

```json
[
  {
    "name": "wlpiaoyi",
    "enabled": true,
    "token": 1234567890
  },
  {
    "name": "wlpiaoyi2",
    "enabled": true,
    "token": 1234567891
  },
  {
    "name": "wlpiaoyi3",
    "enabled": false,
    "token": 1234567892
  }
]
```

`response.json` 继续只放监听、超时和 TLS 配置。`tunnel-client` 不读取 `req-tokens.json`。

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | 客户端名称，长度 1–64，同一文件内唯一。只用于日志和运维识别 |
| `enabled` | boolean | `true` 接受该令牌；`false` 保留配置但拒绝使用 |
| `token` | number | Java `long` 范围内的 JSON 整数 |

启动校验：

- `req-tokens.json` 必须存在，并且顶层是非空数组
- 至少有一项 `enabled: true`
- `name` 不能为空，同一文件内 `name` 和 `token` 都不能重复
- `token` 必须是整数，并且落在 `Long.MIN_VALUE` 到 `Long.MAX_VALUE`
- 字符串、浮点数、布尔值、对象或数组都视为非法
- 文件缺失、不是数组、字段类型不对、缺字段或重复时，`tunnel-server` 启动失败，不监听隧道端口

`enabled: false` 的条目继续占用名称和令牌，避免停用后被另一项复用造成混淆。停用后，持有该令牌的客户端下一次请求会被拒绝。管理端停用、删除或重新发放时会立即关闭该名称下的会话。手工修改 `req-tokens.json` 后重启 `tunnel-server`。

示例里的 `1234567890` 只用于说明字段形态。正式部署使用随机 `long` 令牌，不要把生产令牌写进文档或提交到公开仓库。

### 3.2 tunnel-client：`request.json` 的 `req-token`

一个 `tunnel-client` 进程只持有一条令牌，写在 `request.json` 顶层：

```json
"req-token": 1234567890
```

`req-token` 的类型规则与服务端 `token` 相同，必须是 Java `long` 范围内的 JSON 整数。缺失或非法时，`tunnel-client` 启动失败，不监听本地转发端口。

`request.json` 不配置 `name`。服务端日志用匹配到的 `req-tokens[].name` 标识客户端。

不同 `tunnel-client` 实例使用 `req-tokens` 里不同的启用令牌。同一进程的所有本地监听端口共用这一条 `req-token`。

### 3.3 取值规则

配置和帧内都按 `long` 处理，不再转成文本：

- JSON 整数直接读成 `long`
- 超出 `long` 范围、带小数或不是数字时启动失败
- 帧内按 8 字节大端读写，与现有 `port` 字段的整数编码一致

## 4. 请求帧

本功能改变请求帧布局。升级后的两端必须同时更换 JAR 和配置，旧客户端发出的无令牌请求帧由新服务端拒绝。响应帧布局不变。

新的 `RequestMessage`：

```text
[固定头 10B] [token 8B] [hostLen 2B] [host] [port 4B] [可选 dataLen 2B + data]
```

| 字段 | 长度 | 说明 |
|---|---|---|
| `token` | 8 B | `long` 令牌，大端序 |

`token` 放在固定头之后、目标地址之前。解析时先读 8 字节令牌，再读 `host` / `port`。帧内剩余长度不足 8 字节时，按非法帧关闭会话。

空首帧同样必须带令牌。没有业务载荷时仍然省略 `dataLen` 和 `data`，但保留令牌和目标地址。

加入令牌后，每帧固定多占 8 字节，最大载荷相应缩短。`tunnel-client` 组帧时若超出 16 KiB 上限，按现有超长帧错误处理。

`tls-v2` 下整帧仍由 TLS 1.3 保护，令牌与目标地址一起受到机密性和完整性保护。`legacy-v1` 且关闭 TLS 时，令牌在隧道上可见；该模式只保留给受控网络兼容，正式部署继续使用 `tls-v2`。

ALPN 仍使用现有 `port-forwarder/2`。本方案用请求帧新增字段区分新旧客户端，传输层握手流程不变。

## 5. 校验时机与流程

校验发生在解析出完整请求帧之后、建立或复用目标连接之前。

```text
本地应用 --TCP--> tunnel-client
                      |
                 请求帧携带 req-token
                      |
              TLS 1.3 mTLS（tls-v2）
                      |
                 tunnel-server
                      |  令牌匹配且 enabled=true
                      v
                 TCP --> 目标服务
```

`tunnel-client`：

1. 启动时读取 `req-token`，保存为 `long`
2. 每次组装 `RequestMessage` 时写入该令牌，包括空首帧和后续数据帧
3. 不在本地根据令牌决定目标；目标仍只来自 `dict`

`tunnel-server`：

1. 启动时加载 `req-tokens.json`，建成“`long` 令牌 → 名称 / 启用状态”的只读表
2. mTLS 和现有帧格式校验仍先执行
3. 读取帧内 8 字节令牌，查表
4. 命中且 `enabled: true` 时，才允许 `getTargetWriter()` 和后续转发
5. 令牌缺失、未登记或已停用时，拒绝该客户端的全部请求：关闭当前隧道会话，丢弃该会话里尚未处理的帧，不建目标连接，也不转发已读到的业务数据

一个 `tunnel-client` 进程的所有本地端口共用同一条 `req-token`。这条令牌缺失或错误时，该进程发出的每一条隧道请求都会被拒绝，不会出现“部分端口能通、部分端口不能通”。

同一条隧道会话上的每一帧都重新校验。这样停用令牌后，已建立的会话会在下一帧被切断，不会继续复用旧的目标连接。该客户端之后新建的隧道连接同样会被拒绝，直到它改用正确且已启用的令牌。

同一会话前后两帧的令牌必须相同。后一帧换成另一条也有效的令牌时，同样关闭会话。一条隧道只属于一个 `tunnel-client` 进程，中途更换身份视为异常。

比较直接使用 `long` 相等判断。

## 6. 失败处理

客户端令牌缺失或错误时，服务端不允许该客户端的任何请求。这里的“该客户端”指持有同一条错误令牌、或根本没带合法令牌的那个 `tunnel-client` 进程。

| 情况 | 行为 |
|---|---|
| 服务端缺少 `req-tokens.json`、顶层不是非空数组、没有启用项、名称或令牌重复 | 启动失败 |
| 客户端缺少或非法 `req-token` | 启动失败 |
| 请求帧剩余长度不足 8 字节，读不出令牌 | 拒绝该客户端全部请求：关闭隧道会话，丢弃后续帧，目标连接数为 0 |
| 令牌未登记 | 拒绝该客户端全部请求：关闭隧道会话，不建目标连接，不转发载荷 |
| 令牌已停用 | 拒绝该客户端全部请求：关闭隧道会话，不建目标连接，不转发载荷 |
| 同一客户端随后再次建隧道，令牌仍然缺失或错误 | 继续拒绝，目标连接数保持 0 |
| 同一会话后续帧令牌变化 | 关闭隧道会话，并回收已建立的目标连接 |
| 令牌通过后目标建连失败 | 保持现有行为：结束该会话 |

同一条隧道上一旦判定令牌缺失或错误，不再处理该连接里剩下的请求帧。已经建立的目标连接一并回收。

拒绝时不向 `tunnel-client` 回传“哪一条令牌有效”或已配置名称列表。`tunnel-client` 只看到隧道被关闭，本地应用连接随之结束。

已通过令牌校验的会话，回程 `ResponseMessage` 不携带令牌。回程通道已经绑定在该隧道会话上。

## 7. 日志

成功建连或拒绝时可以记录：

- 连接标识 `clientId`
- 匹配到的客户端 `name`
- 拒绝类别：`missing`、`unknown`、`disabled`、`changed`

日志不记录令牌数值或配置文件内容。DEBUG 转发日志继续只记录长度、方向和会话信息。

启动成功日志记录启用令牌数量，不列出令牌值。名称可以记录，便于确认加载了哪些客户端。

## 8. 与 mTLS 的关系

`tls-v2` 的证书校验保持不变，并且仍然发生在读取任何请求帧之前：

1. TLS 1.3 双向握手
2. ALPN 与协议版本核对
3. 读取请求帧并校验令牌
4. 通过后才连接目标

证书失败的连接不会进入令牌校验。令牌失败的连接不会进入转发。两层都通过后，才允许使用隧道。

`legacy-v1` 若按现有方式关闭 TLS，则令牌成为主要的应用层身份凭据。该模式下令牌缺少传输保护，只用于兼容，不作为新的默认部署方式。

## 9. 实现落点

| 位置 | 改动 |
|---|---|
| `utils.socket` 的 `RequestMessage` | 按 8 字节大端编码和解码 `long` 令牌 |
| `FrameDecodingTest` | 覆盖带令牌请求帧的拆包、粘包、截断和空首帧 |
| 新建令牌表加载器 | 启动时读取 `req-tokens.json`，并校验客户端 `req-token` 为 `long` |
| `ForwardingRequestTokensTest` | 覆盖名单加载、完整 `long` 范围和非法配置 |
| `tunnel-client/ServerReader` | 每条请求帧写入本进程 `req-token` |
| `tunnel-server/ServerReader` | 建目标连接前校验令牌，并记住本会话已接受的令牌 |
| `fw_config/tunnel/request.json` | 增加 `req-token` |
| `fw_config/tunnel/req-tokens.json` | 新建服务端令牌列表。`response.json` 不保存这些条目 |
| [配置说明](configuration.md)、Docker 部署说明 | 实现完成后补上字段说明和升级步骤 |

`ResponseMessage`、目标连接复用、会话配额和 TLS 握手时限保持现状。

## 10. 升级

1. 同时替换 `tunnel-client` 和 `tunnel-server` 的 JAR
2. 新增 `fw_config/tunnel/req-tokens.json`，至少启用一条。`response.json` 不再保留 `req-tokens`
3. 在每个 `request.json` 写入对应的 `req-token`
4. 先重启 `tunnel-server`，再重启各个 `tunnel-client`
5. 只升级一端时，转发应失败，不能静默回到无令牌模式

Docker 部署挂载整个 `fw_config` 目录，因此 `req-tokens.json` 会随配置一起进入容器。启用管理端后该文件必须可写；证书目录仍只读。

## 11. 验收

用本地目标服务统计实际收到的连接，避免只看客户端是否报错。

- 客户端令牌与一条 `enabled: true` 的配置一致时，空首帧和后续数据帧都能转发，双向数据保持一致
- 客户端令牌缺失、未登记或对应项 `enabled: false` 时，该客户端的全部本地端口都不能转发，目标服务收到的连接数为 **0**
- 同一错误客户端连续发起多次请求时，每一次都被拒绝，目标服务连接数仍为 **0**
- 先用启用令牌建立转发，再把该条改为 `enabled: false` 并重启服务端后，原客户端再次请求失败
- 同一会话第二帧改用另一条启用令牌时，会话关闭，已建立的目标连接被回收
- 请求帧在固定头之后不足 8 字节时，会话关闭，目标连接数为 0
- `token` 或 `req-token` 写成字符串、小数或超出 `long` 范围时，对应进程启动失败
- `req-tokens.json` 缺失、全部停用、名称重复或令牌重复时，`tunnel-server` 启动失败
- `request.json` 缺少 `req-token` 时，`tunnel-client` 启动失败
- 两端日志和 DEBUG 输出中没有令牌数值
- `tls-v2` 下无客户端证书的连接仍在握手阶段失败，到不了令牌校验

## 12. 本次不做

- 按令牌限制目标地址或端口
- 在响应帧中回传令牌
- 把令牌校验提前到 TLS 握手内部
- 服务端只保存令牌摘要。当前两端都从本地配置读取 `long` 令牌；若以后增加管理接口，再改为服务端只存摘要
- 字符串令牌或变长令牌字段
