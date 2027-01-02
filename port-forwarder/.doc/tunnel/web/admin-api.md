# tunnel-server Web 管理接口

本文描述 `tunnel-server` 管理端使用的 HTTP 接口。页面和静态资源由同一管理端口提供；业务操作全部走下列接口。实现以本文为准。

相关文档：

- [需求文档](requirements.md)
- [技术文档](technical.md)

## 1. 约定

### 1.1 访问

| 项 | 约定 |
|---|---|
| 示例地址 | `http://127.0.0.1:30011`。实际地址是 `response.json` 的 `bindAddress` 和 `web-management.port` |
| 协议 | HTTP |
| 业务接口方法 | 全部 `POST` |
| 请求体 | `application/json; charset=utf-8` |
| 响应体 | `application/json; charset=utf-8` |
| 字符集 | UTF-8 |
| 请求体上限 | 64 KiB |

`GET` 只用于登录页、管理台页面和静态资源，不作为业务接口。

### 1.2 鉴权

除 `POST /login` 外，所有业务接口都要求已登录。

- 登录成功后，服务器通过 `Set-Cookie` 写入管理会话
- Cookie 名：`fw_admin`
- Cookie 属性：`HttpOnly`、`SameSite=Strict`、`Path=/`
- 浏览器后续请求自动带上该 Cookie
- 不接受把管理员用户名和密码放在 `Authorization` 头里
- 同一时刻只保留一个有效管理员会话。新登录会使旧会话失效
- 会话空闲 30 分钟后失效
- 未登录或会话失效时，业务码为 `40100`

前端收到 `40100` 后跳回登录页 `/`。

### 1.3 统一响应

```json
{
  "code": 20000,
  "message": "success",
  "data": {}
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `code` | number | 业务码 |
| `message` | string | 说明。成功时为 `success`，失败时为可读原因 |
| `data` | object / array / null | 成功时的业务数据。无数据时为 `null` |

| code | HTTP 状态 | 含义 |
|---|---|---|
| 20000 | 200 | 成功 |
| 40000 | 400 | 参数缺失、格式错误或业务校验失败 |
| 40100 | 401 | 未登录或会话失效 |
| 40400 | 404 | 接口不存在，或指定令牌名称不存在 |
| 42900 | 429 | 登录失败次数过多，暂时锁定 |
| 50000 | 500 | 服务器内部错误 |

失败时 `data` 为 `null`。`message` 可直接展示给管理员，例如 `token name already exists`、`at least one token must stay enabled`。

### 1.4 令牌值

客户端令牌是 Java `long`。浏览器不能安全表示全部 `long`，因此：

- 列表、详情、统计都不返回完整令牌
- 新建和重新发放成功时，`data.token` 使用十进制字符串，例如 `"1234567890"`、`"-1"`
- 请求里的 `token` 可以是 JSON 整数，也可以是十进制整数字符串
- 字符串、小数、超出 `long` 范围的值返回 `40000`

`req-tokens.json` 里的 `token` 仍然保存为 JSON 整数。

### 1.5 公共字段

令牌对象在列表和详情中都不返回完整 `token`。

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | 令牌名称，长度 1–64，名单内唯一 |
| `enabled` | boolean | `true` 接受该令牌 |
| `online` | boolean | 当前连接数大于 0 时为 `true` |
| `connections` | number | 当前隧道会话数 |
| `upBytes` | number | 累计上行业务字节 |
| `downBytes` | number | 累计下行业务字节 |
| `tokenMask` | string | 掩码。保留十进制末 4 位，其余用 `*`。不足 4 位时全部显示为 `*` |

时间字段一律使用毫秒时间戳。没有发生过的时间返回 `null`。

### 1.6 分页

列表类接口未传 `page`、`pageSize` 时，分别为 `1` 和 `15`。`pageSize` 最大 `200`。`page` 超过末页时回到最后一页。非法分页参数返回 `40000`。

分页结果：

| 字段 | 类型 | 说明 |
|---|---|---|
| `page` | number | 当前页码 |
| `pageSize` | number | 每页条数 |
| `total` | number | 总条数 |
| `items` | array | 当前页数据 |

### 1.7 接口一览

| 类型 | 路径 | 登录 | 说明 |
|---|---|---|---|
| POST | `/login` | 否 | 管理员登录 |
| POST | `/logout` | 是 | 退出登录 |
| POST | `/token/list` | 是 | 令牌列表 |
| POST | `/token/detail` | 是 | 单条令牌详情 |
| POST | `/token/create` | 是 | 新增令牌并一次性返回完整令牌 |
| POST | `/token/update` | 是 | 修改令牌名称 |
| POST | `/token/set-enabled` | 是 | 启用或停用令牌 |
| POST | `/token/reissue` | 是 | 重新发放令牌 |
| POST | `/token/delete` | 是 | 删除令牌 |
| POST | `/token/sessions` | 是 | 某条令牌的当前会话 |
| POST | `/token/unmatched` | 是 | 未匹配拒绝摘要 |
| POST | `/metrics/get` | 是 | 按令牌查询统计，并返回当前连接占用 |
| POST | `/metrics/reset` | 是 | 清零一条令牌的流量 |
| POST | `/handshake/list` | 是 | 查询握手历史，并返回当前连接占用 |

## 2. 登录与会话

### 2.1 登录

- 类型：`POST`
- 路径：`/login`
- 登录：否

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `username` | string | 是 | 对应 `web-management.username` |
| `password` | string | 是 | 对应 `web-management.password` |

请求示例：

```json
{
  "username": "admin",
  "password": "admin"
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `username` | string | 已登录的管理员用户名 |

同时返回：

```http
Set-Cookie: fw_admin=<会话值>; Path=/; HttpOnly; SameSite=Strict
```

会话值只放在 Cookie 中，不放进响应体。

失败：

| 情况 | code | message 示例 |
|---|---|---|
| 用户名或密码为空 | 40000 | `username and password are required` |
| 用户名或密码错误 | 40100 | `invalid username or password` |
| 失败次数过多 | 42900 | `login temporarily locked` |

### 2.2 退出

- 类型：`POST`
- 路径：`/logout`
- 登录：是

请求体可为 `{}`。成功后当前会话失效，并返回过期 Cookie。成功时 `data` 为 `null`。

## 3. 令牌

### 3.1 令牌列表

- 类型：`POST`
- 路径：`/token/list`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `keyword` | string | 否 | 按名称包含匹配。省略或空字符串表示不过滤 |
| `page` | number | 否 | 页码，从 1 开始。缺省为 `1` |
| `pageSize` | number | 否 | 每页条数，`1–200`。缺省为 `15` |

结果按 `name` 排序后分页。

`items` 每一项包含 [1.5](#15-公共字段) 中的公共字段。

成功响应示例：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "page": 1,
    "pageSize": 15,
    "total": 1,
    "items": [
      {
        "name": "wlpiaoyi",
        "enabled": true,
        "online": true,
        "connections": 2,
        "upBytes": 1200,
        "downBytes": 3400,
        "tokenMask": "******7890"
      }
    ]
  }
}
```

### 3.2 令牌详情

- 类型：`POST`
- 路径：`/token/detail`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |

成功时 `data` 在公共字段之外还包括：

| 字段 | 类型 | 说明 |
|---|---|---|
| `lastAcceptedAt` | number / null | 最近一次校验成功时间 |
| `lastRejectedAt` | number / null | 最近一次被拒绝时间 |
| `lastRejectReason` | string / null | `disabled` 或 `changed` |
| `lastRejectPeer` | string / null | 最近一次拒绝的来源地址 |

名称不存在时返回 `40400`。

### 3.3 新增令牌

- 类型：`POST`
- 路径：`/token/create`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |
| `enabled` | boolean | 否 | 缺省为 `true` |
| `token` | number / string | 否 | 省略时由服务器随机生成 |

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | 新令牌名称 |
| `enabled` | boolean | 启用状态 |
| `token` | string | 完整令牌的十进制字符串。只在本次响应中返回 |

失败：名称或令牌重复、名称非法、令牌非法、新增后将没有任何启用令牌，返回 `40000`。

### 3.4 修改名称

- 类型：`POST`
- 路径：`/token/update`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 当前名称 |
| `newName` | string | 是 | 新名称 |

成功时 `data` 为 `null`。改名不中断当前会话，统计跟随新名称。名称不存在返回 `40400`。新名称重复或非法返回 `40000`。

### 3.5 启用或停用

- 类型：`POST`
- 路径：`/token/set-enabled`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |
| `enabled` | boolean | 是 | `true` 启用，`false` 停用 |

停用后立即关闭该名称下的当前会话，统计保留。停用后若不再有任何启用令牌，返回 `40000`。成功时 `data` 为 `null`。

### 3.6 重新发放

- 类型：`POST`
- 路径：`/token/reissue`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |
| `token` | number / string | 否 | 省略时由服务器随机生成 |

成功后旧令牌立即失效，该名称下当前会话全部关闭，累计流量保留。`data.token` 为新令牌的十进制字符串，只在本次响应中返回。

### 3.7 删除令牌

- 类型：`POST`
- 路径：`/token/delete`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |

成功后删除该名称，关闭其当前会话，并删除其累计流量。删除后若不再有任何启用令牌，返回 `40000`。成功时 `data` 为 `null`。

### 3.8 当前会话

- 类型：`POST`
- 路径：`/token/sessions`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |
| `page` | number | 否 | 缺省为 `1` |
| `pageSize` | number | 否 | 缺省为 `15` |

结果按 `startedAt` 升序分页。

`items` 每一项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `sessionId` | number | 隧道会话标识 |
| `peer` | string | 对端地址 |
| `startedAt` | number | 开始时间 |
| `durationMs` | number | 已持续时间 |
| `target` | string / null | 当前目标 `主机:端口` |
| `upBytes` | number | 该会话上行字节 |
| `downBytes` | number | 该会话下行字节 |

名称不存在返回 `40400`。

### 3.9 未匹配拒绝

- 类型：`POST`
- 路径：`/token/unmatched`
- 登录：是

请求体可为 `{}`。用于查看没有对应名单项的拒绝，包括 `unknown` 和 `missing`。

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `count` | number | 进程启动后的累计次数 |
| `lastRejectedAt` | number / null | 最近一次时间 |
| `lastRejectReason` | string / null | `unknown` 或 `missing` |
| `lastRejectPeer` | string / null | 最近一次来源地址 |

该摘要不落地，重启后清零。

## 4. 统计

统计按令牌名称累计。停用令牌不清理统计。删除令牌才丢掉该名称的计数。重新发放和改名都不清零。

流量计数落地到 `web-management.metricsDir`，默认 `fw_config/tunnel/token-metrics`。一个名称一份文件。启动时只读回累计字节，不在启动时改写文件。之后每天本地 0 点落地一次，关闭服务时再落地一次。`/metrics/get` 返回内存中的累计值。当前连接数不落地，重启后从 0 开始。

### 4.1 查询统计

- 类型：`POST`
- 路径：`/metrics/get`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `keyword` | string | 否 | 按名称包含匹配 |
| `page` | number | 否 | 缺省为 `1` |
| `pageSize` | number | 否 | 缺省为 `15` |

结果按 `name` 排序后分页。

`data` 在分页字段之外还包括当前连接占用 `occupancy`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `handshakeUsed` | number | 当前占用的握手名额 |
| `handshakeLimit` | number | `maxPendingHandshakes` |
| `sessionUsed` | number | 当前占用的转发名额 |
| `sessionLimit` | number | `maxConcurrentSessions` |
| `rejectedHandshakes` | number | 进程启动后因握手名额不足拒绝的次数 |
| `rejectedSessions` | number | 进程启动后因转发名额不足拒绝的次数 |
| `timestamp` | number | 占用采集时间 |

`items` 每一项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | 令牌名称 |
| `enabled` | boolean | 启用状态 |
| `connections` | number | 当前连接数 |
| `upBytes` | number | 累计上行字节 |
| `downBytes` | number | 累计下行字节 |
| `timestamp` | number | 采集时间 |

### 4.2 清零一条令牌的流量

- 类型：`POST`
- 路径：`/metrics/reset`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 令牌名称 |

成功时把该名称的 `upBytes`、`downBytes` 置 0，`connections` 保持当前值，并立即落地该名称的统计文件。`data` 返回清零后的该条统计，字段与 `/metrics/get` 的单项相同。

名称不存在返回 `40400`。

### 4.3 握手历史

- 类型：`POST`
- 路径：`/handshake/list`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `keyword` | string | 否 | 按对端地址、结果或会话标识包含匹配 |
| `page` | number | 否 | 缺省为 `1` |
| `pageSize` | number | 否 | 缺省为 `15` |

结果按结束时间从新到旧分页。进程内最多保留最近 500 条，重启后清空。未启用 TLS 的监听不产生握手记录。

`data` 同时返回当前连接占用 `occupancy`，字段与 `/metrics/get` 相同。

`items` 每一项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 本次进程内的握手记录序号 |
| `clientId` | number | 隧道会话标识 |
| `peer` | string | 对端地址 |
| `listenPort` | number | 隧道监听端口 |
| `startedAt` | number | 开始时间 |
| `finishedAt` | number | 结束时间 |
| `durationMs` | number | 握手阶段耗时 |
| `outcome` | string | `accepted`、`handshake-failed`、`timeout`、`handshake-quota`、`session-quota` 或 `closed` |
| `handshakeUsed` | number | 该次握手结束时占用的握手名额 |
| `handshakeLimit` | number | 该次握手结束时的握手上限 |
| `sessionUsed` | number | 该次握手结束时占用的转发名额 |
| `sessionLimit` | number | 该次握手结束时的转发上限 |

记录不包含证书、令牌或业务载荷。

## 5. 页面与静态资源

| 方法 | 路径 | 登录 | 说明 |
|---|---|---|---|
| GET | `/` | 否 | 登录页 |
| GET | `/app.html` | 是 | 令牌列表 |
| GET | `/token.html` | 是 | 令牌详情 |
| GET | `/metrics.html` | 是 | 统计页。流量统计和握手历史用页签分开展示，每个页签都显示连接占用 |
| GET | `/css/app.css` | 否 | 样式 |
| GET | `/js/api.js` | 否 | 接口封装 |
| GET | `/js/i18n.js` | 否 | 中英文切换 |
| GET | `/js/theme.js` | 否 | 浅色、深色和跟随系统 |
| GET | `/js/ui.js` | 否 | 毛玻璃下拉和确认框 |
| GET | `/js/login.js` | 否 | 登录页脚本 |
| GET | `/js/app.js` | 是 | 列表页脚本 |
| GET | `/js/token.js` | 是 | 详情页脚本 |
| GET | `/js/metrics.js` | 是 | 统计页脚本 |
| GET | `/i18n/zh-CN.json` | 否 | 中文文案 |
| GET | `/i18n/en.json` | 否 | 英文文案 |
| GET | `/background-img-dark` | 否 | 深色背景图。未配置或文件不存在时返回 404。响应可缓存；`If-None-Match` 命中时返回 304 |
| GET | `/background-img-light` | 否 | 浅色背景图。未配置或文件不存在时返回 404。响应可缓存；`If-None-Match` 命中时返回 304 |

未登录访问需要登录的页面时，重定向到 `/`。静态脚本本身可以下载，但其中不包含令牌名单或统计数据；真正的数据接口仍要登录。

未知路径返回 `40400`。

## 6. 错误示例

未登录：

```json
{
  "code": 40100,
  "message": "unauthorized",
  "data": null
}
```

停用最后一条启用令牌：

```json
{
  "code": 40000,
  "message": "at least one token must stay enabled",
  "data": null
}
```
