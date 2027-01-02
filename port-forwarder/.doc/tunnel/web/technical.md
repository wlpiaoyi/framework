# tunnel-server Web 管理端技术文档

状态：**已实现**。本文给出实现 [需求文档](requirements.md) 的技术方案。接口字段以 [管理接口](admin-api.md) 为准。

相关文档：

- [需求文档](requirements.md)
- [管理接口](admin-api.md)
- [配置说明](../configuration.md)
- [客户端令牌校验](../client-token-auth.md)

## 1. 目标与约束

### 1.1 要做成的系统

管理端和隧道服务跑在同一个 `tunnel-server` 进程里：

```text
管理员浏览器 --HTTP--> bindAddress:web-management.port
                            |
                       登录会话 / 静态页面 / JSON 接口
                            |
              令牌名单、会话登记、按令牌累计流量
                            |
tunnel-client --mTLS--> bindAddress:port --> 目标 TCP
```

- 管理端口只处理页面和 JSON，不转发隧道业务
- 令牌校验仍发生在每条 `RequestMessage` 上
- 管理端改名单后立即替换进程内校验表，并写回 `req-tokens.json`
- 停用、删除、重新发放时，关闭该名称下仍在使用旧令牌的隧道会话

### 1.2 开发与运行基线

| 项目 | 约定 |
|---|---|
| JDK | 21 |
| 管理 HTTP | `com.sun.net.httpserver.HttpServer` |
| 页面 | HTML5、CSS、原生 JavaScript。文件放在 `tunnel-server` 的 `src/main/resources/web/` |
| JSON | 管理接口使用普通 Gson，把 `long` 计数写成 JSON 数字，不写成字符串 |
| 日志 | 沿用现有 Logback，前缀 `[fw-res]` |

不引入独立前端工程、Node.js 或额外 HTTP 框架。

### 1.3 与现有实现的关系

当前 `tunnel-server` 启动顺序是：读取 `response.json`，加载 `req-tokens.json`，再监听隧道端口。令牌表启动后只读。管理端上线后：

- 隧道监听、mTLS、帧格式和拒绝类别保持不变
- `ForwardingRequestTokens` 增加可替换的内存表，以及按管理端变更写回文件的能力
- 手工改 `req-tokens.json` 仍要重启后生效
- `web-management.enabled` 不为 `true` 时，不创建管理 HTTP，行为与现在一致

## 2. 模块划分

代码继续放在现有 `tunnel-server` 模块，不新建 Maven 工程。

```text
port-forwarder/tunnel-server/src/main/java/.../tunnel/server/
  AppLoader.java
  Server.java
  ServerReader.java
  ClientReader.java
  web/
    WebManagementConfig.java
    AdminHttpServer.java
    AdminService.java
    AdminSession.java
    TokenStore.java
    TokenSessionRegistry.java
    TokenMetrics.java
    HandshakeHistory.java
    ConnectionOccupancy.java
    AdminAppearance.java
port-forwarder/tunnel-server/src/main/resources/web/
  index.html
  app.html
  token.html
  metrics.html
  css/app.css
  i18n/zh-CN.json
  i18n/en.json
  js/api.js
  js/i18n.js
  js/theme.js
  js/ui.js
  js/login.js
  js/app.js
  js/token.js
  js/metrics.js
```

`utils.socket` 继续负责帧编解码和 `ForwardingRequestTokens` 的校验入口。管理端需要的热替换、会话登记和流量累计放在 `tunnel-server`，避免把 HTTP 管理逻辑推进公共 socket 模块。

## 3. 启动与停止

### 3.1 启动顺序

1. 读取 `response.json`
2. 加载并校验 `req-tokens.json`
3. 若 `web-management.enabled` 为 `true`，校验管理配置
4. 从统计目录只读回各令牌的累计字节
5. 先绑定管理端口，再监听隧道端口
6. 任一步失败则启动失败；管理端口已绑定但隧道监听失败时，关闭管理端口

`enabled` 为 `true` 时，管理端口绑定失败会导致整个进程退出，避免隧道已对外、管理端状态不明。

### 3.2 停止顺序

进程退出时：

1. 停止管理 HTTP
2. 关闭隧道监听和现有会话
3. 把当前累计字节按令牌写回统计目录

关闭钩子可以重复调用，统计落地也允许重复执行。

### 3.3 线程

- 隧道继续使用现有 accept 平台线程和虚拟线程读循环
- 管理 HTTP 使用独立虚拟线程执行器
- 令牌表替换、文件写入、统计落地使用同一把管理锁，避免名单和统计文件交错写坏
- 转发路径只读取当前令牌表和累加计数，不在转发线程上写配置文件

## 4. 配置

### 4.1 `response.json` 的 `web-management`

```json
"web-management": {
  "enabled": true,
  "port": 30011,
  "username": "admin",
  "password": "admin",
  "metricsDir": "fw_config/tunnel/token-metrics"
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `enabled` | 启用管理端时必填 | 只有 JSON 布尔值 `true` 才启动管理端 |
| `port` | `enabled=true` 时必填 | `1–65535`，且不得等于隧道 `port` |
| `username` | `enabled=true` 时必填 | 去掉首尾空白后长度 1–64 |
| `password` | `enabled=true` 时必填 | 去掉首尾空白后不能为空。示例 `admin` 只用于本地演示 |
| `metricsDir` | 否 | 统计落地目录。省略时使用 `fw_config/tunnel/token-metrics`。相对进程工作目录，且必须落在该目录内 |

管理端绑定地址不单独配置，使用顶层 `bindAddress`。仓库示例是 `0.0.0.0:30011`。

缺少整个 `web-management`，或 `enabled` 为 `false`，都不启动管理端，也不要求 `metricsDir`。

### 4.1.1 背景图和毛玻璃

背景图写在 `response.json` 顶层，与 `web-management` 同级：

```json
"background-img-dark": "fw_config/tunnel/bg/Dark.jpg",
"background-img-light": "fw_config/tunnel/bg/Light.jpeg",
"glass-clarity": 42
```

- `background-img-dark`、`background-img-light` 可选。路径相对进程工作目录，且必须落在该目录内。对应主题下路径已配置并且图片文件存在时，登录页和管理台使用这张图作背景，卡片保持毛玻璃。深色模式用前者，浅色和跟随系统解析出的浅色用后者。支持 `jpg`、`jpeg`、`png`、`webp`、`gif`。某一主题的文件不存在时，该主题回退默认云母底。
- `glass-clarity` 可选，取值 `0–100`，省略时为 `42`。数值越大毛玻璃越清晰、模糊越小。

登录页也要显示背景，因此 `/background-img-dark` 和 `/background-img-light` 不校验会话，只输出启动时读入的对应图片。

启动时把背景图读进内存，并按内容计算 ETag。页面用 `/background-img-light?v=<etag>` 这类带版本号的地址引用图片。响应带 `ETag`、`Last-Modified` 和 `Cache-Control: private, max-age=604800, immutable`。浏览器再次打开页面时复用缓存；请求带上相同 `If-None-Match` 时返回 304。更换背景图后重启 `tunnel-server`，ETag 变化，浏览器会重新下载。

### 4.2 `req-tokens.json`

文件格式保持现状，顶层仍是数组：

```json
[
  {
    "name": "wlpiaoyi",
    "enabled": true,
    "token": 1234567890
  }
]
```

管理端是运行中改写该文件的唯一入口。写入时先写同目录临时文件，再替换正式文件。`token` 继续保存为 JSON 整数，覆盖完整 `long` 范围。

## 5. 登录会话

### 5.1 校验

登录接口比较请求中的用户名、密码与 `web-management` 中的值。比较使用固定时间比较，避免按字符提前返回。失败时统一返回用户名或密码错误。

连续失败 5 次后锁定 5 分钟。锁定期内即使口令正确也拒绝登录。锁定只作用于管理登录，不影响隧道转发。

### 5.2 Cookie

登录成功后：

- 生成 32 字节随机管理会话值，编码为十六进制
- 通过 `Set-Cookie` 写入浏览器
- Cookie 名：`fw_admin`
- 属性：`HttpOnly`、`SameSite=Strict`、`Path=/`
- 响应体不返回该会话值

同一时刻只保留一个有效会话。新登录覆盖旧值，旧 Cookie 立即失效。退出登录时清空服务端会话值，并让浏览器 Cookie 过期。

### 5.3 超时

会话空闲超时 30 分钟。每次通过鉴权的业务请求刷新最后访问时间。超时后业务接口返回未授权，页面回到登录页。

登录页和登录接口不要求会话。管理台页面在未登录时重定向到 `/`。

## 6. 令牌维护

### 6.1 内存表

`TokenStore` 持有当前名单。校验仍走 `ForwardingRequestTokens.authorize(long)`。管理端每次成功变更后，用新的不可变表整体替换旧表，转发线程只看到完整的新表或旧表。

名称是管理端识别一条令牌的主键。列表、详情、启停、改名、删除、重新发放和统计都按 `name` 定位。

### 6.2 变更步骤

一次写操作按下面顺序执行：

1. 在管理锁内基于当前名单生成新名单
2. 校验名称、令牌唯一，且至少保留一条启用令牌
3. 写回 `req-tokens.json`
4. 写文件成功后替换内存表
5. 按变更类型更新统计键、关闭旧会话
6. 写操作日志，只记录管理员用户名、动作和令牌名称

写文件失败时不替换内存表，接口返回内部错误。

### 6.3 各类变更的运行时效果

| 操作 | 内存表 | 已建立会话 | 统计 |
|---|---|---|---|
| 新增 | 立即接受新令牌 | 无 | 从 0 开始，或接上同名落地文件中仍保留的计数 |
| 改名 | 立即改用新名称 | 不中断。会话登记改到新名称下 | 累计流量随名称迁移 |
| 启用 | 立即接受该令牌 | 无 | 保留原计数 |
| 停用 | 立即拒绝该令牌 | 关闭该名称下全部会话 | 保留 |
| 重新发放 | 旧值立即失效，新值立即生效 | 关闭该名称下全部会话 | 保留 |
| 删除 | 立即移除 | 关闭该名称下全部会话 | 删除该名称计数，下次落地去掉对应文件 |

随机关注令牌时，使用 `SecureRandom` 生成 `long`，若与现有值重复则重试。生成结果允许为负数、`0`、`Long.MIN_VALUE` 和 `Long.MAX_VALUE`。

### 6.4 关闭旧会话

`ServerReader` 在首帧令牌通过后，向 `TokenSessionRegistry` 登记：

- 令牌名称
- 当前令牌值
- 隧道 `clientId`
- 对端地址
- 开始时间
- 会话关闭回调

停用、删除、重新发放时，登记表找出该名称下的会话并调用关闭回调。关闭后由现有传输层回收目标连接。改名只更新登记表中的名称。

会话结束时，无论是对端断开、目标失败还是管理端切断，都从当前连接列表移除。

## 7. 连接状态

`tunnel-server` 没有控制连接。`connections > 0` 视为在线。

每条已通过令牌校验的隧道会话记录：

| 字段 | 来源 |
|---|---|
| `sessionId` | 隧道 `clientId` |
| `peer` | 入站对端 `主机:端口` |
| `startedAt` | 首帧通过校验的时间 |
| `upBytes` / `downBytes` | 该会话已转发的业务载荷 |
| `target` | 当前目标 `主机:端口`。尚未连上目标时为 `null` |

一个会话先后连接多个目标时，只保留当前目标。目标连接关闭后，若会话还在，`target` 置空，直到下一次建连。

校验成功时更新该名称的 `lastAcceptedAt`。校验失败时：

- `disabled`、`changed`：记到对应名称的最近拒绝
- `unknown`、`missing`：记入未匹配拒绝摘要，不挂到某一条名单

`missing` 发生在读不出合法请求帧时，此时可能还没有可用的名称。

## 8. 流量统计

### 8.1 采集

- 上行：`ServerReader` 把已校验请求的业务载荷写到目标之后累加
- 下行：`ClientReader` 把目标回程业务载荷写回隧道之后累加
- 只统计实际写出的业务字节，不含帧头、令牌字段和 TLS 记录开销
- `legacy-v1` 按解密或加密后的业务字节计数

计数器用 `LongAdder` 或同等并发累加结构。列表接口读取快照，不暂停转发。

### 8.2 落地

统计目录默认 `fw_config/tunnel/token-metrics`。每个令牌名称对应一份文件。文件名使用名称的 UTF-8 百分号编码，避免名称里的路径字符。文件内容：

```json
{
  "name": "wlpiaoyi",
  "upBytes": 1200,
  "downBytes": 3400
}
```

落地规则与 lanproxy 端口统计相同，只是主键换成令牌名称：

1. 启动时只读目录中的文件，装进内存。目录不存在或为空时从 0 开始。启动过程不改写这些文件。
2. 每天本地 0 点落地一次。
3. 进程退出时再落地一次。
4. 管理端清零某条令牌后立即写回该名称的文件。
5. 删除令牌后，下一次落地去掉对应文件。
6. 改名时，内存计数迁到新名称；下一次落地写出新文件名，并去掉旧文件。

当前连接数、在线状态、会话列表、未匹配拒绝摘要、握手历史和连接占用不落地。重启后这些值从空开始。

### 8.3 握手历史与连接占用

启用 TLS 的隧道监听在握手结束时通知管理端。记录结果包括通过、握手失败、超时、握手名额已满、转发名额已满和任务未能启动。`HandshakeHistory` 只保留最近 500 条。`/metrics/get` 和 `/handshake/list` 都返回当前握手名额、转发名额占用及累计拒绝次数。统计页用页签分开流量统计和握手历史，两个页签都展示这些占用。

落地文件中的计数写成 JSON 数字。读回时同时接受数字和整数字符串，避免手工改文件后启动失败。

## 9. 页面

| 路径 | 登录 | 内容 |
|---|---|---|
| `/` | 否 | 登录页 |
| `/app.html` | 是 | 令牌列表，默认首页 |
| `/token.html` | 是 | 单条令牌详情、当前会话和该令牌流量。页头有返回按钮 |
| `/metrics.html` | 是 | 用页签分别展示流量统计和握手历史。名称可进入该令牌详情。每个页签都显示当前连接占用 |

页面支持中文和英文，默认跟随浏览器语言，可在页面上切换。外观支持跟随系统、浅色和深色，选择保存在 Cookie 中。卡片使用毛玻璃。列表和统计默认每 5 秒刷新，可暂停。删除、重新发放、清零和退出前弹出确认。

管理台页头左侧放页面标题和说明，右侧放导航、外观、语言和退出。窗口较窄时，这一组功能模块换到标题下方，仍然靠右排列。令牌列表和统计列表都可以进入令牌详情。详情页标题上方的返回按钮回到进入前所在的列表：从令牌列表进入则回到令牌列表，从统计进入则回到统计页。

浏览器里的 JavaScript 不能安全表示全部 Java `long`。因此：

- 列表和详情不返回完整令牌
- 新建和重新发放成功时，完整令牌以十进制字符串放在 `data.token`
- 页面原样展示该字符串，供管理员复制到 `tunnel-client` 的 `request.json`

静态资源只允许输出白名单中的文件。路径包含 `..` 时直接拒绝。

## 10. 安全

- 管理密码只用于登录比较，不写日志，不出现在页面脚本和接口响应中
- 客户端完整令牌只保存在 `req-tokens.json`，以及新建或重新发放的那一次响应
- 管理 Cookie 与客户端 `long` 令牌分开
- 业务接口只接受带有效 `fw_admin` Cookie 的请求，不接受 `Authorization` 头里的管理员口令
- `SameSite=Strict` 用于降低跨站写入风险
- 请求体上限 64 KiB
- 操作日志记录登录成功或失败、令牌变更、清零和退出，不记录密码和令牌值

客户端令牌在 `req-tokens.json` 和请求帧中仍按 `long` 现值保存和校验。本期不改为只存摘要。

## 11. 实现落点

| 需求 | 实现要点 |
|---|---|
| 登录认证 | `AdminHttpServer` + `AdminSession` |
| 维护令牌 | `TokenStore` 写回 `req-tokens.json` 并替换校验表 |
| 热更新生效 | `ForwardingRequestTokens` 支持替换服务端名单 |
| 切断旧会话 | `TokenSessionRegistry` 调用隧道会话关闭 |
| 连接情况 | 会话登记表提供当前连接快照 |
| 流量统计 | `TokenMetrics` 按名称累计并落地 |
| 握手历史与连接占用 | `ForwardingTransport` 通知握手结果；`HandshakeHistory` 保留最近 500 条；`ConnectionOccupancy` 读取当前握手名额和转发名额 |
| 页面 | `resources/web` 由管理端口输出 |

## 12. 验收对照

实现完成后，按 [需求文档第 13 节](requirements.md) 验收。技术上还要确认：

- `enabled=false` 时进程不监听管理端口
- 管理接口返回的累计字节是 JSON 数字
- 新建接口返回的 `token` 是十进制字符串，且与随后写入的 `req-tokens.json` 数值一致
- 停用令牌后，对应会话的 `outboundCount` 回到 0
- 启动日志可以记录管理监听地址和管理员用户名，不能记录密码
