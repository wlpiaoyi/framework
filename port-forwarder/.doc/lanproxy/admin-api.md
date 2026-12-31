# lanproxy 管理接口

本文描述 `proxy-server` 管理台使用的 HTTP 接口。页面和静态资源仍由同一管理端口提供；业务操作全部走下列接口。实现以本文为准，不再使用原 lanproxy 的整表覆盖接口 `POST /config/update`。

相关文档：

- [技术文档](technical.md)
- [功能需求](requirements.md)

## 1. 约定

### 1.1 访问

| 项 | 约定 |
|---|---|
| 默认地址 | `http://127.0.0.1:8090` |
| 协议 | HTTP。管理端口默认只绑本机 |
| 业务接口方法 | 全部 `POST` |
| 请求体 | `application/json; charset=utf-8` |
| 响应体 | `application/json; charset=utf-8` |
| 字符集 | UTF-8 |

`GET` 只用于登录页、管理台页面和静态资源，不作为业务接口。

### 1.2 鉴权

除 `POST /login` 外，所有业务接口都要求已登录。

- 登录成功后，服务器通过 `Set-Cookie` 写入会话令牌
- Cookie 名：`token`
- Cookie 属性：`HttpOnly`、`SameSite=Strict`、`Path=/`
- 浏览器后续请求自动带上该 Cookie
- 不接受把管理员用户名和密码放在 `Authorization` 头里
- 同一时刻只保留一个有效管理员会话。新登录会使旧会话失效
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
| 40400 | 404 | 接口不存在，或指定客户端不存在 |
| 50000 | 500 | 服务器内部错误 |

失败时 `data` 为 `null`。`message` 可直接展示给管理员，例如 `clientId already exists`、`inetPort already used: 18080`。

### 1.4 公共字段

客户端对象在列表和详情中都不返回 token 明文，也不返回 `tokenHash`。

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识。只允许字母、数字、连字符，长度 1–64。对应文件 `{clientId}.json` |
| `name` | string | 显示名称，长度 1–64 |
| `status` | number | `1` 在线，`0` 离线。以当前是否存在该客户端的控制连接为准 |
| `mappings` | array | 该客户端当前页的映射列表 |

映射对象：

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | 映射名称，长度 1–64 |
| `inetPort` | number | 服务器对外端口，整数，`1–65535`，全局唯一 |
| `lanHost` | string | 内网主机，允许主机名、IPv4、IPv6 |
| `lanPort` | number | 内网端口，整数，`1–65535` |
| `enabled` | boolean | `true` 启用并监听该对外端口；`false` 停用，端口不再转发。缺省按启用处理 |

### 1.5 接口一览

| 类型 | 路径 | 登录 | 说明 |
|---|---|---|---|
| POST | `/login` | 否 | 管理员登录 |
| POST | `/logout` | 是 | 退出登录 |
| POST | `/client/list` | 是 | 客户端列表 |
| POST | `/client/detail` | 是 | 单个客户端详情 |
| POST | `/client/create` | 是 | 新增客户端并一次性返回 token |
| POST | `/client/update` | 是 | 修改客户端名称 |
| POST | `/client/delete` | 是 | 删除客户端 |
| POST | `/client/reissue-token` | 是 | 重新发放 token |
| POST | `/mapping/create` | 是 | 给指定客户端新增映射 |
| POST | `/mapping/update` | 是 | 修改一条映射 |
| POST | `/mapping/set-enabled` | 是 | 启用或停用一条映射 |
| POST | `/mapping/delete` | 是 | 删除一条映射 |
| POST | `/metrics/get` | 是 | 查询映射端口统计 |
| POST | `/metrics/getandreset` | 是 | 查询统计并清零流量计数 |

## 2. 登录与会话

### 2.1 登录

- 类型：`POST`
- 路径：`/login`
- 登录：否

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `username` | string | 是 | 管理员用户名，对应 `server.json` 的 `admin.username` |
| `password` | string | 是 | 管理员密码，对应环境变量 `admin.passwordEnv` 的值 |

请求示例：

```json
{
  "username": "admin",
  "password": "******"
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `username` | string | 已登录的管理员用户名 |

成功响应示例：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "username": "admin"
  }
}
```

同时返回：

```http
Set-Cookie: token=<会话令牌>; Path=/; HttpOnly; SameSite=Strict
```

会话令牌只放在 Cookie 中，不放进响应体。

失败：

| 情况 | code | message 示例 |
|---|---|---|
| 用户名或密码为空 | 40000 | `username and password are required` |
| 用户名或密码错误 | 40000 | `invalid username or password` |

### 2.2 退出

- 类型：`POST`
- 路径：`/logout`
- 登录：是

请求参数：无。请求体使用 `{}`。

成功时 `data` 为 `null`。服务器清除当前会话，并使 Cookie 失效。

## 3. 客户端

客户端数据来自 `server.json` 中 `dataFile` 目录。列表接口扫描该目录；写操作只改对应的 `{clientId}.json`。

### 3.1 客户端列表

- 类型：`POST`
- 路径：`/client/list`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `page` | number | 否 | 页码，从 1 开始。缺省为 `1` |
| `pageSize` | number | 否 | 每页条数，`1–200`。缺省为 `15` |

未传分页参数时按第 1 页、每页 15 条返回。`page` 超过末页时回到最后一页。列表按 `clientId` 排序。

请求示例：

```json
{
  "page": 1,
  "pageSize": 15
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `page` | number | 当前页码 |
| `pageSize` | number | 每页条数 |
| `total` | number | 客户端总数 |
| `items` | array | 当前页客户端。每一项见下表 |

`items` 每一项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识 |
| `name` | string | 显示名称 |
| `status` | number | `1` 在线，`0` 离线 |
| `mappingCount` | number | 映射条数 |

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
        "clientId": "office-a",
        "name": "办公室",
        "status": 1,
        "mappingCount": 2
      }
    ]
  }
}
```

列表不返回 token、`tokenHash` 和映射明细。非法的 `page`、`pageSize` 返回 `40000`。

### 3.2 客户端详情

- 类型：`POST`
- 路径：`/client/detail`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 要查看的客户端 |
| `page` | number | 否 | 映射页码，从 1 开始。缺省为 `1` |
| `pageSize` | number | 否 | 每页映射条数，`1–200`。缺省为 `15` |

映射按 `inetPort` 排序后分页。`page` 超过末页时回到最后一页。

请求示例：

```json
{
  "clientId": "office-a",
  "page": 1,
  "pageSize": 15
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识 |
| `name` | string | 显示名称 |
| `status` | number | `1` 在线，`0` 离线 |
| `mappings` | array | 当前页映射，元素见公共字段 |
| `page` | number | 当前页码 |
| `pageSize` | number | 每页条数 |
| `total` | number | 该客户端映射总数 |

成功响应示例：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "clientId": "office-a",
    "name": "办公室",
    "status": 1,
    "mappings": [
      {
        "name": "内网站点",
        "inetPort": 18080,
        "lanHost": "127.0.0.1",
        "lanPort": 80,
        "enabled": true
      }
    ],
    "page": 1,
    "pageSize": 15,
    "total": 1
  }
}
```

失败：客户端不存在时返回 `40400`。

### 3.3 新增客户端

- 类型：`POST`
- 路径：`/client/create`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 新客户端标识 |
| `name` | string | 是 | 显示名称 |

请求示例：

```json
{
  "clientId": "office-a",
  "name": "办公室"
}
```

服务器生成 token，写入 `dataFile/{clientId}.json`，映射列表为空。

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识 |
| `name` | string | 显示名称 |
| `token` | string | 连接 token 明文。只在本次响应中返回一次 |

成功响应示例：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "clientId": "office-a",
    "name": "办公室",
    "token": "一次返回的连接令牌"
  }
}
```

管理台必须提示管理员立即复制 token，并写入该客户端的 `client.json`。之后的列表和详情都不再返回该明文。

失败：

| 情况 | code |
|---|---|
| `clientId` 或 `name` 为空、格式非法 | 40000 |
| `clientId` 已存在 | 40000 |

### 3.4 修改客户端

- 类型：`POST`
- 路径：`/client/update`
- 登录：是

只改名称，不改 `clientId`，不改 token，不改映射。

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 要修改的客户端 |
| `name` | string | 是 | 新的显示名称 |

请求示例：

```json
{
  "clientId": "office-a",
  "name": "总部办公室"
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识 |
| `name` | string | 更新后的名称 |

失败：客户端不存在返回 `40400`；名称为空返回 `40000`。

### 3.5 删除客户端

- 类型：`POST`
- 路径：`/client/delete`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 要删除的客户端 |

请求示例：

```json
{
  "clientId": "office-a"
}
```

成功后：

- 删除 `dataFile/{clientId}.json`
- 该客户端 token 立即失效
- 若当前在线，关闭其控制连接和数据连接
- 停止该客户端全部映射端口的对外转发；已无其他引用的端口停止监听

成功时 `data` 为 `null`。客户端不存在返回 `40400`。

### 3.6 重新发放 token

- 类型：`POST`
- 路径：`/client/reissue-token`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 要重发 token 的客户端 |

请求示例：

```json
{
  "clientId": "office-a"
}
```

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `clientId` | string | 客户端标识 |
| `token` | string | 新 token 明文。只在本次响应中返回一次 |

成功后旧 token 立即失效。若该客户端当前在线，关闭其控制连接和数据连接，客户端需改用新 token 重连。

失败：客户端不存在返回 `40400`。

## 4. 映射

映射属于某一个客户端。增删改和启用停用都只写该客户端的 JSON，并立即热更新监听。

同一 `inetPort` 不能出现在两个客户端，也不能在同一客户端重复。停用中的映射仍占用原来的 `inetPort`。

### 4.1 新增映射

- 类型：`POST`
- 路径：`/mapping/create`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 映射所属客户端 |
| `name` | string | 是 | 映射名称 |
| `inetPort` | number | 是 | 服务器对外端口 |
| `lanHost` | string | 是 | 内网主机 |
| `lanPort` | number | 是 | 内网端口 |

请求示例：

```json
{
  "clientId": "office-a",
  "name": "内网站点",
  "inetPort": 18080,
  "lanHost": "127.0.0.1",
  "lanPort": 80
}
```

成功时 `data` 返回刚写入的映射对象：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "name": "内网站点",
    "inetPort": 18080,
    "lanHost": "127.0.0.1",
    "lanPort": 80,
    "enabled": true
  }
}
```

新增映射默认启用。若该客户端当前在线，服务器开始或保持对 `inetPort` 的监听。

失败：

| 情况 | code |
|---|---|
| 客户端不存在 | 40400 |
| 字段缺失、端口越界、主机为空 | 40000 |
| `inetPort` 已被占用 | 40000 |

### 4.2 修改映射

- 类型：`POST`
- 路径：`/mapping/update`
- 登录：是

用原来的 `inetPort` 定位要改的映射。

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 映射所属客户端 |
| `inetPort` | number | 是 | 修改前的对外端口，用来定位原映射 |
| `name` | string | 是 | 新的映射名称 |
| `newInetPort` | number | 是 | 新的对外端口。不改端口时与 `inetPort` 相同 |
| `lanHost` | string | 是 | 新的内网主机 |
| `lanPort` | number | 是 | 新的内网端口 |

请求示例：

```json
{
  "clientId": "office-a",
  "inetPort": 18080,
  "name": "内网站点",
  "newInetPort": 18080,
  "lanHost": "192.168.1.10",
  "lanPort": 8080
}
```

成功时 `data` 返回更新后的映射对象，字段与新增映射成功响应相同。

热更新效果：

- 内网目标变化时，关闭仍指向旧目标的用户连接
- 对外端口变化时，停止旧端口监听；仅当该映射当前为启用时，才启动新端口监听
- 修改映射不会改变原来的 `enabled`

失败：客户端或原映射不存在返回 `40400`；新端口冲突或字段非法返回 `40000`。

### 4.3 启用或停用映射

- 类型：`POST`
- 路径：`/mapping/set-enabled`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 映射所属客户端 |
| `inetPort` | number | 是 | 要启用或停用的对外端口 |
| `enabled` | boolean | 是 | `true` 启用，`false` 停用 |

请求示例：

```json
{
  "clientId": "office-a",
  "inetPort": 18080,
  "enabled": false
}
```

成功时 `data` 返回更新后的映射对象，字段与新增映射成功响应相同。停用后立即关闭该端口上的用户连接并停止监听，该端口不能再访问，也不再提供穿透；`inetPort` 仍被这条映射占用。停用不清理该端口已累计的统计。重新启用后立即恢复监听。已经处于目标状态时直接返回当前映射。

成功响应示例：

```json
{
  "code": 20000,
  "message": "success",
  "data": {
    "name": "内网站点",
    "inetPort": 18080,
    "lanHost": "127.0.0.1",
    "lanPort": 80,
    "enabled": false
  }
}
```

失败：客户端或映射不存在返回 `40400`；`enabled` 不是布尔值或端口非法返回 `40000`。重新启用时若端口绑定失败，返回 `40000`。

### 4.4 删除映射

- 类型：`POST`
- 路径：`/mapping/delete`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `clientId` | string | 是 | 映射所属客户端 |
| `inetPort` | number | 是 | 要删除的对外端口 |

请求示例：

```json
{
  "clientId": "office-a",
  "inetPort": 18080
}
```

成功后删除该映射，关闭该端口上的用户连接，并停止该端口监听。成功时 `data` 为 `null`。

失败：客户端或映射不存在返回 `40400`。

## 5. 统计

统计按映射端口累计。停用映射不清理该端口统计。删除映射才丢掉该端口计数。

流量计数按端口落地到 `server.json` 的 `metricsFile` 目录，一个端口一份 `{port}.json`。启动时只从这些文件读回统计，不在启动时改写文件。落地文件中的计数是 JSON 数字；若旧文件把计数写成了数字字符串，启动时同样读回。之后每天本地 0 点落地一次，关闭服务时再落地一次。`/metrics/get` 返回的是内存中的累计值，启动成功后应包含上次落地的数字。当前连接数不落地，重启后从 0 开始。

### 5.1 查询统计

- 类型：`POST`
- 路径：`/metrics/get`
- 登录：是

请求参数：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `page` | number | 否 | 页码，从 1 开始。缺省为 `1` |
| `pageSize` | number | 否 | 每页条数，`1–200`。缺省为 `15` |

结果按 `port` 排序后分页。`page` 超过末页时回到最后一页。

成功时 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `page` | number | 当前页码 |
| `pageSize` | number | 每页条数 |
| `total` | number | 统计端口总数 |
| `items` | array | 当前页统计。每一项见下表 |

`items` 每一项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `port` | number | 映射端口 |
| `clientId` | string | 该端口所属客户端 |
| `readBytes` | number | 流入字节累计 |
| `wroteBytes` | number | 流出字节累计 |
| `readMsgs` | number | 流入次数累计 |
| `wroteMsgs` | number | 流出次数累计 |
| `channels` | number | 当前连接数 |
| `timestamp` | number | 采集时间，毫秒时间戳 |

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
        "port": 18080,
        "clientId": "office-a",
        "readBytes": 1024,
        "wroteBytes": 2048,
        "readMsgs": 10,
        "wroteMsgs": 12,
        "channels": 1,
        "timestamp": 1767062400000
      }
    ]
  }
}
```

尚未产生流量的映射端口可以不出现在结果中。管理台按 `port` 展示即可。

### 5.2 查询并清零

- 类型：`POST`
- 路径：`/metrics/getandreset`
- 登录：是

请求参数与 `/metrics/get` 相同。返回字段也与 `/metrics/get` 相同，返回的是清零前的当前页。

返回后将全部端口的 `readBytes`、`wroteBytes`、`readMsgs`、`wroteMsgs` 置 0，不只清当前页。`channels` 保持当前连接数，不清零。清零后立即按端口写入 `metricsFile` 目录。

## 6. 前端调用约定

- 使用 `fetch`，`credentials: "same-origin"`，以便带上会话 Cookie
- `Content-Type` 固定为 `application/json; charset=utf-8`
- 先看 HTTP 状态，再看业务码 `code`
- `40100` 时跳转 `/`
- `40000`、`40400`、`50000` 时展示 `message`
- 新增客户端、重发 token 成功后，只在当前页展示一次 `data.token`

## 7. 与旧接口的关系

| 旧路径 | 现状 |
|---|---|
| `POST /config/detail` | 由 `/client/list` 和 `/client/detail` 替代 |
| `POST /config/update` | 废弃。不再整表覆盖 |
| `POST /login` | 保留。成功后令牌只放 Cookie |
| `POST /logout` | 保留 |
| `POST /metrics/get` | 保留，并增加 `clientId` |
| `POST /metrics/getandreset` | 保留，并增加 `clientId` |
