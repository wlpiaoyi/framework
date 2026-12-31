# lanproxy 开发计划

本文把反向穿透的实现拆成若干阶段。每一阶段结束后先停下来，由你验证结果。你确认通过后，才进入下一阶段。未确认前，不开始后续阶段的开发。

依据：

- [功能需求](requirements.md)
- [技术文档](technical.md)
- [管理接口](admin-api.md)

开发基线：JDK 21，管理界面为 HTML5 + 原生 JavaScript。现有正向隧道 `tunnel-client` / `tunnel-server` 保持不动。

## 1. 协作方式

1. 我只做当前阶段列出的内容。
2. 阶段完成后，我会给出：改了哪些模块、如何启动、建议你按哪几条验收。
3. 你按该阶段的验证表逐条看结果。
4. 你回复通过后，我再开始下一阶段。
5. 你指出问题后，我只修当前阶段，修完再请你复验。
6. 当前阶段未通过，不把问题滚到下一阶段一起做。
7. 每阶段的实测结果用表格记在本文对应阶段末尾。
8. 每一阶段交付的代码都必须带详细注释和日志，编写规则见下一节。缺注释或缺关键日志视为本阶段未完成。

验证环境默认是本机：

- 工作目录能读到 `fw_config/lanproxy/`
- 已设置管理员密码和 TLS 相关环境变量
- 管理台用浏览器打开 `http://127.0.0.1:8090`
- 转发验证可用本机 TCP 服务，例如一个简单的 HTTP 或 echo 服务

本机 Maven 不在 PATH 时，使用：

```text
C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd
```

父 POM 默认 `skipTests=true`。跑协议测试时需要加 `-DskipTests=false`。不要用 `-am test -DskipTests=false` 把 `utils` 的整套测试一起拉进来。

## 2. 注释与日志编写规则

从阶段 1 起，新增和改动的 Java、配置说明、管理台脚本都要按本节编写。阶段 8 的“日志无敏感信息”是收尾复核，不是到那时才开始写日志。

### 2.1 注释

目标：后来阅读的人不用先猜意图，就能看懂这段代码为什么存在、在什么线程上跑、失败时怎么收尾。

必须写注释的位置：

| 位置 | 要求 |
|---|---|
| 类、枚举、对外记录类型 | 用类注释说明职责、所属进程、和哪些连接或配置协作 |
| 公开方法、被其他类调用的包内方法 | 说明做什么、关键参数、返回值、失败时抛什么或返回什么 |
| 协议字段、帧编解码、组帧缓冲 | 说明长度字段含义、半帧如何保留、何时复位 |
| TLS、认证、token 校验 | 说明先握手后读帧、校验顺序、拒绝时关闭哪条连接 |
| 并发与生命周期 | 说明哪把锁、哪个线程写、会话何时登记和注销、关闭顺序 |
| 容易误用的分支 | 说明为什么这样处理，例如配对前暂停读取、重复上线拒绝新连接 |

编写约定：

- 注释使用中文，与现有 `tunnel-client` / `tunnel-server` 保持同一风格
- 类注释写职责和边界；方法注释写流程和失败路径；关键分支用简短行注释
- 注释解释意图、约束和副作用，不重复代码字面意思
- 修改行为时同步改注释，避免注释和代码不一致
- 测试类至少用方法名或注释标明覆盖点，例如拆包、粘包、错误 token
- 配置文件旁的文档要写清字段含义、环境变量名、相对路径基准

可以不写的内容：

- getter、简单赋值、一眼能看懂的局部变量
- 为凑数量而写的空注释

### 2.2 日志

目标：启动、监听、认证、上下线、拒绝、关闭都能在 INFO 里对上；排查时再开 DEBUG。日志帮助验收，也帮助以后查转发问题。

必须打日志的节点：

| 节点 | 级别 | 至少包含 |
|---|---|---|
| 进程启动、配置加载完成 | INFO | 监听地址、端口、`dataFile` 或 `clientId`、服务器地址 |
| 开始监听、停止监听 | INFO | 地址、端口、TLS 版本、ALPN |
| TLS 握手成功或失败 | INFO / WARN | 对端地址、失败类别 |
| 认证成功、认证拒绝、重复上线 | INFO | `clientId`、对端地址、拒绝原因 |
| 客户端上线、离线 | INFO | `clientId`、对端地址 |
| 映射端口开始或停止监听 | INFO | `inetPort`、`clientId` |
| 用户会话建立、配对完成、关闭 | INFO | `sessionId`、`clientId`、`inetPort`、关闭原因 |
| 连接配额用尽、配置非法、启动失败 | WARN / ERROR | 资源名、文件名、失败原因 |
| 单次读写、帧类型、字节数 | DEBUG | `sessionId`、方向、长度 |

日志格式：

- 使用 SLF4J，服务器前缀 `[lanproxy-server]`，客户端前缀 `[lanproxy-client]`
- 一条日志一事，字段用 `key=value`，例如 `clientId=office-a peer=/127.0.0.1:58586 reason=invalid-credentials`
- 默认级别 INFO。DEBUG 必须先判断 `log.isDebugEnabled()`，或使用不会提前拼接大字符串的写法
- 正常关闭、对端断开用 INFO 或 DEBUG；真正异常用 ERROR，并带失败类别
- 服务器写入 `.logs/lanproxy-server-info.log` 与 `.logs/lanproxy-server-error.log`
- 客户端写入 `.logs/lanproxy-client-info.log` 与 `.logs/lanproxy-client-error.log`

禁止写入日志的内容：

- token 明文、token 摘要、管理员密码、密钥库密码
- 私钥、证书文件内容
- 用户业务载荷、`TRANSFER` 帧内容、HTTP 正文
- 完整认证帧字节

`clientId`、`sessionId`、地址、端口、帧类型、字节数、拒绝原因可以记录。

### 2.3 每阶段都要核对

每一阶段验收时同时看代码和运行日志：

| 序号 | 检查项 | 期望 |
|---|---|---|
| C1 | 本阶段新增或改动的类、关键方法 | 有符合 2.1 的注释 |
| C2 | 本阶段新增的启动、连接、成功、失败路径 | 有符合 2.2 的日志 |
| C3 | 日志内容 | 没有 token、密码、业务载荷 |

缺注释、缺关键日志，或日志里出现敏感信息，本阶段不通过。

## 3. 阶段总览

| 阶段 | 名称 | 你要看到的结果 | 当前状态 |
|---|---|---|---|
| 1 | 工程骨架与协议 | 新模块能编译；帧能正确编解码 | 通过 |
| 2 | TLS 接入与 token 校验 | 正确 token 能上线，错误 token 被拒绝 | 通过 |
| 3 | 单客户端单映射转发 | 外部端口能转到内网 TCP 服务 | 通过 |
| 4 | 多会话、断线与重连 | 并发访问、断开清理、客户端重连都正常 | 通过 |
| 5 | 多客户端与按文件存储 | 多个客户端互不影响，数据按目录中的 JSON 保存 | 通过 |
| 6 | 管理接口 | 不用页面，直接调接口就能完成登录、发 token、改映射 | 通过 |
| 7 | Web 管理台 | 浏览器里能完成登录、客户端、映射、统计 | 通过 |
| 8 | 配额、日志与收尾验收 | 超限拒绝、日志无敏感信息，整条链路可交付 | 待验证 |

## 4. 阶段 1：工程骨架与协议

### 目标

搭好 `proxy-protocol`、`proxy-server`、`proxy-client` 三个模块，先把二进制帧做对。本阶段不要求真正转发业务流量。

### 本阶段做

- 在 `port-forwarder` 下新增三个 Maven 模块
- 实现帧编解码：长度、类型、序号、URI、载荷
- 覆盖拆包、粘包、超长帧、非法长度
- 服务器和客户端能以空进程启动，读到各自配置后退出或保持待后续接入

### 本阶段不做

- TLS 握手
- token 校验
- 映射监听
- 管理台页面

### 交付

- 可编译的三个模块
- 协议单测
- 示例配置：`server.json`、`client.json`，以及空的 `clients` 目录

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 在仓库根目录执行模块编译 | 编译成功 |
| 2 | 运行 `proxy-protocol` 测试 | 拆包、粘包、超长帧、非法长度都有结果 |
| 3 | 查看目录 | 已出现 `proxy-protocol`、`proxy-server`、`proxy-client` |
| 4 | 编译现有 `tunnel-client`、`tunnel-server` | 仍能按原方式编译 |

### 建议命令

在仓库根目录执行：

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-protocol,port-forwarder/proxy-server,port-forwarder/proxy-client,port-forwarder/tunnel-client,port-forwarder/tunnel-server -am package
& $mvn -pl port-forwarder/proxy-protocol test -DskipTests=false
```

启动空进程：

```powershell
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar
```

两条命令都要在仓库根目录运行，进程才能读到 `fw_config/lanproxy/`。阶段 1 的进程读完配置后保持空闲，Ctrl+C 结束。

### 通过标准

- 编译通过
- 协议测试通过
- 现有正向隧道仍能按原方式编译
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 1 结果

记录时间：2026-12-30。状态：**通过**。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 新模块编译 | `proxy-protocol`、`proxy-server`、`proxy-client` 均为 `BUILD SUCCESS` | 通过 |
| 2 | 协议测试 | `ProxyFrameCodecTest`：Tests run: 7, Failures: 0, Errors: 0, Skipped: 0 | 通过 |
| 3 | 目录与示例配置 | 已有三个模块目录；`fw_config/lanproxy/server.json`、`client.json`、`clients/` | 通过 |
| 4 | 正向隧道编译 | `tunnel-server`、`tunnel-client` 均为 `BUILD SUCCESS` | 通过 |
| 5 | 空进程读配置 | 服务器日志：`bindAddress=0.0.0.0 port=4900 dataFile=fw_config/lanproxy/clients`；客户端日志：`clientId=office-a server=127.0.0.1:4900` | 通过 |

协议测试覆盖：

| 用例 | 覆盖点 | 结果 |
|---|---|---|
| `encodeThenDecodeRoundTrip` | 完整帧往返 | 通过 |
| `splitFrameWaitsUntilComplete` | 拆包，按字节喂入直到收齐 | 通过 |
| `stickyFramesAreDecodedSeparately` | 粘包，两帧一次喂入后拆开 | 通过 |
| `oversizedDeclaredLengthIsRejected` | 声明长度超过 1 MiB | 通过 |
| `illegalShortLengthIsRejected` | 声明长度小于最小 body | 通过 |
| `uriLengthBeyondBodyIsRejected` | URI 长度越过剩余字节 | 通过 |
| `unknownTypeIsRejected` | 未知类型 | 通过 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `port-forwarder/pom.xml` | 加入三个新模块 |
| `port-forwarder/proxy-protocol` | 帧编解码与单测 |
| `port-forwarder/proxy-server` | 读 `server.json` 后空闲等待 |
| `port-forwarder/proxy-client` | 读 `client.json` 后空闲等待，拒绝映射表 |
| `fw_config/lanproxy/` | 示例配置和空 `clients` 目录 |

## 5. 阶段 2：TLS 接入与 token 校验

### 目标

客户端能连上服务器，并用管理台将要发放的那种 token 完成认证。本阶段可以用预先放好的客户端 JSON 和 token，还不做 Web 管理台。

### 本阶段做

- 服务器接入端口只开 TLS 1.3
- 客户端校验服务器证书和 ALPN `lanproxy/1`
- `AUTH` 携带 `clientId` 和 token
- 服务器读取 `dataFile` 目录中对应 JSON，校验 `tokenHash`
- 正确 token 返回 `AUTH_OK`，错误 token、未知 `clientId` 关闭连接
- 同一 `clientId` 重复上线时，拒绝新连接
- 按第 2 节补齐本阶段及阶段 1 已交付代码的注释和日志

### 本阶段不做

- 映射端口转发
- 管理 HTTP
- 页面

### 交付

- 服务器、客户端启动方式
- 一份可用的服务器证书和客户端信任库说明
- 一份预置客户端 JSON，内含 `tokenHash`
- 客户端 `client.json` 中的 token 配置说明

### token 在哪里

阶段 2 还没有管理台，token 是预先放好的，不写在日志里。

| 内容 | 位置 | 字段 |
|---|---|---|
| 客户端拿去登录的 token 明文 | `fw_config/lanproxy/client.json` | `token` |
| 当前客户端身份 | `fw_config/lanproxy/client.json` | `clientId` |
| 服务器保存的校验材料 | `fw_config/lanproxy/clients/office-a.json` | `tokenHash` |

`client.json` 里当前明文是 `dev-office-a-token`。服务器文件只保存它的 SHA-256 摘要，不保存明文。客户端启动时从 `client.json` 读取 token，放进 `AUTH` 帧发给服务器；服务器按 `clientId` 找到 `office-a.json`，再比对摘要。

验证错误 token 时，只改 `client.json` 的 `token`，不要改 `office-a.json`。看完后把 `token` 改回 `dev-office-a-token`。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 启动 `proxy-server` | 接入端口在监听，且不是明文协议 |
| 2 | 打开 `fw_config/lanproxy/client.json`，确认 `clientId=office-a`、`token=dev-office-a-token`，再启动 `proxy-client` | 客户端日志显示认证成功，服务器显示该客户端在线 |
| 3 | 把 `client.json` 的 `token` 改成任意错误值后重连 | 被拒绝，服务器不把该客户端标为在线 |
| 4 | 使用未登记的 `clientId` 连接 | 被拒绝 |
| 5 | 同一客户端再开第二个进程 | 第二条控制连接被拒绝，第一条仍在线 |
| 6 | 停掉客户端 | 服务器侧该客户端变为离线 |
| 7 | 查看本阶段及阶段 1 的类和方法注释 | 符合第 2.1 节 |
| 8 | 查看启动、握手、认证成功、拒绝、离线日志 | 符合第 2.2 节 |
| 9 | 查看服务器和客户端日志 | 没有 token、密码、业务载荷 |

### 建议命令

证书和密码见 [TLS 凭据](tls-credentials.md)。先在仓库根目录打包：

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package
```

设置本机演示密码并启动服务器：

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

另开终端启动客户端：

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar
```

先打开这两个文件核对身份材料：

- `fw_config/lanproxy/client.json`：`clientId` 为 `office-a`，`token` 为 `dev-office-a-token`
- `fw_config/lanproxy/clients/office-a.json`：只有 `tokenHash`，没有 token 明文

验证错误 token、未知 `clientId` 时，临时改 `fw_config/lanproxy/client.json`，看完后改回。

### 通过标准

- 只有持有正确 token 的客户端能保持控制连接
- 错误凭证不能上线
- 重复上线不影响已在线的那条连接
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 2 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。token 明文位置已写进验证步骤：`fw_config/lanproxy/client.json` 的 `token`。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 接入端口监听且为 TLS | `0.0.0.0:4900` 监听，明文写入收到 TLS Alert | 通过 |
| 2 | 正确 token 上线 | 使用 `client.json` 中的 `office-a` / `dev-office-a-token` 可上线 | 通过 |
| 3 | 错误 token 被拒绝 | 改错 `client.json` 的 `token` 后被拒绝 | 通过 |
| 4 | 未知 `clientId` 被拒绝 | 未登记 `clientId` 被拒绝 | 通过 |
| 5 | 重复上线被拒绝 | 第二进程被拒绝，第一条保持在线 | 通过 |
| 6 | 客户端停止后离线 | 服务器记录该客户端离线 | 通过 |
| 7 | 注释符合第 2.1 节 | 阶段 1、阶段 2 代码已补中文注释 | 通过 |
| 8 | 关键路径日志符合第 2.2 节 | 启动、握手、认证、上下线日志可对上 | 通过 |
| 9 | 日志无敏感信息 | 日志未出现 token、密码或 token 摘要 | 通过 |

本轮注释和日志相关编译：

| 项 | 结果 |
|---|---|
| `proxy-protocol`、`proxy-server`、`proxy-client` 打包 | `BUILD SUCCESS` |
| `proxy-protocol` 测试 | Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-server` | TLS 1.3 接入、AUTH 校验、在线登记 |
| `proxy-client` | TLS 1.3 连接、证书/ALPN 校验、发送 AUTH |
| `fw_config/lanproxy/clients/office-a.json` | 预置 `tokenHash` |
| `fw_config/lanproxy/client.json` | 预置本地开发 token |
| `port-forwarder/.doc/lanproxy/tls-credentials.md` | 证书生成和启动说明 |

## 6. 阶段 3：单客户端单映射转发

### 目标

打通第一条反向转发链路。映射先写在服务器的客户端 JSON 里，仍不依赖管理台。

### 本阶段做

- 服务器按映射监听 `inetPort`
- 外部用户连上后，服务器通过控制连接下发 `CONNECT`
- 客户端按本次下发的 `lanHost:lanPort` 连接内网
- 客户端再建数据连接，数据连接也校验同一 token
- 双向转发 TCP 字节
- 任一侧断开后关闭配对连接
- 客户端配置中仍然没有映射表

### 本阶段不做

- 多客户端
- 管理台改映射
- 页面

### 交付

- 一条预置映射：`18080 -> 127.0.0.1:18081`，写在 `fw_config/lanproxy/clients/office-a.json`
- 启动和访问说明

映射只写在服务器客户端文件里。token 明文仍在 `fw_config/lanproxy/client.json`。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 在本机 `127.0.0.1:18081` 启动一个 HTTP 服务 | 直接访问该端口能看到页面内容 |
| 2 | 启动服务器和已认证的客户端 | 客户端在线，服务器开始监听 `18080` |
| 3 | 从本机访问 `127.0.0.1:18080` | 拿到内网服务的响应 |
| 4 | 若内网服务是 HTTP | 页面或接口内容与直接访问 `18081` 一致 |
| 5 | 停掉内网服务后再访问映射端口 | 这次访问失败，且服务器、客户端进程仍在 |
| 6 | 客户端离线后再访问映射端口 | 连接被关闭 |
| 7 | 查看客户端目录和 `client.json` | 客户端本地没有映射表 |

### 通过标准

- 外部访问映射端口，等价于访问客户端可达的内网服务
- 客户端离线或内网服务不可达时，转发失败且进程不退出
- 客户端仍然不保存映射
- 注释和日志符合第 2 节

### 建议命令

先在仓库根目录打包，并准备一个内网 HTTP 服务。下面用 Python 在 `18081` 提供页面；页面内容可自定。

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package

New-Item -ItemType Directory -Force "$env:TEMP\lanproxy-http" | Out-Null
Set-Content -Path "$env:TEMP\lanproxy-http\index.html" -Value "lanproxy-phase3-ok" -Encoding ascii
Start-Process -FilePath py -ArgumentList @('-3','-m','http.server','18081','--bind','127.0.0.1') -WorkingDirectory "$env:TEMP\lanproxy-http"
curl.exe http://127.0.0.1:18081/
```

设置本机演示密码并启动服务器、客户端。token 仍从 `fw_config/lanproxy/client.json` 读取。

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar
```

然后访问映射端口：

```powershell
curl.exe http://127.0.0.1:18080/
```

查看映射：打开 `fw_config/lanproxy/clients/office-a.json`，应能看到 `inetPort=18080`、`lanPort=18081`。再打开 `fw_config/lanproxy/client.json`，这里不应出现映射字段。

未通过则停在本阶段。

### 阶段 3 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。转发按技术文档第 6 节实现；第 6.3 节心跳放到阶段 4。

预置映射在 `fw_config/lanproxy/clients/office-a.json`：`18080 -> 127.0.0.1:18081`。token 明文仍在 `fw_config/lanproxy/client.json`。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 内网服务可访问 | `curl http://127.0.0.1:18081/` 返回 `lanproxy-phase3-ok` | 通过 |
| 2 | 服务器与客户端上线 | 服务器：`mapping-listen inetPort=18080`、`client-online clientId=office-a`；客户端：`auth-ok clientId=office-a` | 通过 |
| 3 | 映射端口拿到内网响应 | `curl http://127.0.0.1:18080/` 返回 `lanproxy-phase3-ok` | 通过 |
| 4 | HTTP 内容正确 | 映射端口响应与直接访问 `18081` 一致 | 通过 |
| 5 | 内网服务停掉后进程仍在 | 停掉 `18081` 后访问 `18080` 失败；服务器、客户端仍在。重新拉起 `18081` 后映射端口再次返回页面内容 | 通过 |
| 6 | 客户端离线后映射端口关闭连接 | 停掉客户端后访问 `18080` 失败；服务器日志：`user-rejected ... reason=client-offline` | 通过 |
| 7 | 客户端本地无映射表 | `fw_config/lanproxy/client.json` 无 `mappings`、`lanHost`、`inetPort` | 通过 |
| 8 | 注释和日志符合第 2 节 | 映射监听、会话建立/配对/关闭、内网失败均有中文注释和 INFO 日志；日志未出现 token、密码或页面正文 | 通过 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-protocol` | `CONNECT` 内网目标编解码；`TRANSFER` 超单帧载荷时拆帧 |
| `proxy-server` | 映射端口监听、用户会话、数据连接配对与转发 |
| `proxy-client` | 按 `CONNECT` 连接内网并建立数据连接；校验 `TRANSFER.uri=sessionId` |
| `fw_config/lanproxy/clients/office-a.json` | 预置 `18080 -> 127.0.0.1:18081` |

## 7. 阶段 4：多会话、断线与重连

### 目标

一条映射能同时服务多个外部连接，断开和重连后状态能收回来。

### 本阶段做

- 同一 `inetPort` 上的多条用户会话
- 每条会话独立 `sessionId`、数据连接、内网连接
- 用户断开、内网断开、数据连接断开时的清理
- 关闭前刷出已排队数据
- 控制连接断开后，客户端关闭内网连接并退避重连
- 心跳：写空闲发心跳，读空闲断开

### 本阶段不做

- 管理台
- 多客户端互相隔离的完整验收，放到阶段 5

### 交付

- 并发访问说明
- 断线与重连说明

### 并发访问

内网 HTTP 若用单线程 `http.server`，并发请求会排队。验证并发时请用可同时处理多连接的服务，例如：

```powershell
New-Item -ItemType Directory -Force "$env:TEMP\lanproxy-http" | Out-Null
Set-Content -Path "$env:TEMP\lanproxy-http\index.html" -Value "lanproxy-phase4-ok" -Encoding ascii
@'
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
import os
os.chdir(os.path.dirname(os.path.abspath(__file__)))
ThreadingHTTPServer(("127.0.0.1", 18081), SimpleHTTPRequestHandler).serve_forever()
'@ | Set-Content -Path "$env:TEMP\lanproxy-http\serve.py" -Encoding ascii
Start-Process -FilePath py -ArgumentList @('-3', "$env:TEMP\lanproxy-http\serve.py") -WindowStyle Hidden
```

然后同时访问映射端口：

```powershell
1..8 | ForEach-Object { Start-Job { curl.exe -sS --max-time 10 http://127.0.0.1:18080/ } } | Wait-Job | Receive-Job
```

每条请求都应返回与直接访问 `18081` 相同的内容。服务器日志里同一时刻会出现多个不同的 `sessionId`。

### 断线与重连

- 停掉内网服务后，已有或新的映射访问结束；服务器和客户端进程保持运行
- 内网服务恢复后，新的映射访问再次成功
- 停掉客户端后，映射端口拒绝新连接；再启动客户端后恢复转发
- 客户端进程保持运行时，断开控制连接（例如停掉服务器再拉起）。旧的外部会话关闭；客户端按 1 秒起倍增、上限 60 秒重连，成功后间隔回到 1 秒
- 控制连接和数据连接在写空闲时互发 `HEARTBEAT`；读空闲 60 秒关闭。用户映射连接 1200 秒无读写关闭。心跳细节默认在 DEBUG

token 明文仍在 `fw_config/lanproxy/client.json`。映射仍只在 `fw_config/lanproxy/clients/office-a.json`。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 同时打开多个到同一映射端口的连接 | 都能拿到内网响应 |
| 2 | 关掉其中一条外部连接 | 其他连接仍可用 |
| 3 | 访问过程中停掉内网服务 | 对应外部连接结束 |
| 4 | 重启内网服务后再次访问 | 新的外部访问恢复成功 |
| 5 | 停掉客户端再启动 | 能自动重新认证上线，映射端口再次可用 |
| 6 | 人为断开控制连接 | 旧的外部会话被清掉，客户端随后重连成功 |
| 7 | 查看本阶段注释和日志 | 符合第 2 节，日志无 token、密码、业务载荷 |

### 通过标准

- 并发会话互不串数据
- 单条会话结束不影响同端口其他会话
- 客户端断线后能重新上线并恢复转发
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 4 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 同端口多连接并发 | 8 路同时 `curl http://127.0.0.1:18080/` 均返回 `lanproxy-phase4-ok`；日志中同时出现多个 `sessionId` | 通过 |
| 2 | 关闭一条连接不影响其余 | 一条 keep-alive 连接保持期间，另一路 `curl` 仍返回页面；关掉该连接后再访问仍成功 | 通过 |
| 3 | 内网断开后对应外部连接结束 | 停掉 `18081` 后访问 `18080` 得到空响应；服务器、客户端进程仍在 | 通过 |
| 4 | 内网恢复后新访问成功 | 重新拉起 `18081` 后映射端口再次返回 `lanproxy-phase4-ok` | 通过 |
| 5 | 客户端重启后恢复转发 | 停掉客户端后映射访问失败，日志 `user-rejected ... reason=client-offline`；再启动后 `auth-ok`，映射恢复 | 通过 |
| 6 | 控制连接断开后清理并重连 | 保持中的用户连接在停掉服务器后读到结束；客户端日志 `reconnect-wait delayMillis=1000` 随后倍增；服务器起来后自动 `auth-ok`，映射再次返回页面 | 通过 |
| 7 | 注释和日志符合第 2 节 | 多会话、心跳、空闲关闭、重连均有中文注释和 INFO 日志；日志未出现 token、密码或页面正文 | 通过 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-protocol` | `IdleKeepAlive`：写空闲心跳、读空闲关闭、用户连接空闲关闭 |
| `proxy-server` | 多会话独立转发；会话关闭前刷出用户字节；控制/数据连接心跳 |
| `proxy-client` | 多会话；控制连接断开后关闭内网会话并退避重连；心跳 |

## 8. 阶段 5：多客户端与按文件存储

### 目标

一台服务器同时接入多个客户端。每个客户端对应 `dataFile` 目录里的一份 JSON。

### 本阶段做

- 启动时扫描 `dataFile/*.json`
- 文件名与 `clientId` 一致
- 不同客户端使用各自 token
- 不同客户端的映射端口相互独立
- `inetPort` 全局唯一
- 一个客户端离线，只影响它自己的映射端口
- 非法文件、重复端口、文件名与 `clientId` 不一致时拒绝加载

### 本阶段不做

- Web 页面
- 管理接口，放到阶段 6

### 交付

- 至少两份客户端 JSON 示例
- 两个客户端的启动说明

当前预置：

| 客户端 | 服务器文件 | 客户端配置 | 映射 | token 明文 |
|---|---|---|---|---|
| `office-a` | `fw_config/lanproxy/clients/office-a.json` | `fw_config/lanproxy/client.json` | 以该 JSON 当前内容为准 | `dev-office-a-token` |
| `home-pc` | `fw_config/lanproxy/clients/home-pc.json` | `fw_config/lanproxy/client-home-pc.json` | `18082 -> 127.0.0.1:18083` | `dev-home-pc-token` |

服务器文件只保存 `tokenHash`。两个客户端必须使用各自 token。

### 建议命令

先打包。`home-pc` 的内网演示服务监听 `18083`。`office-a` 的内网服务按它自己的映射准备。

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package

New-Item -ItemType Directory -Force "$env:TEMP\lanproxy-http-home" | Out-Null
Set-Content -Path "$env:TEMP\lanproxy-http-home\index.html" -Value "lanproxy-phase5-home" -Encoding ascii
Start-Process -FilePath py -ArgumentList @('-3','-m','http.server','18083','--bind','127.0.0.1') -WorkingDirectory "$env:TEMP\lanproxy-http-home"
```

启动服务器后，分别启动两个客户端：

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar
```

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar fw_config/lanproxy/client-home-pc.json
```

访问 `home-pc` 映射：

```powershell
curl.exe http://127.0.0.1:18082/
```

验证重复端口时，临时把 `home-pc.json` 的 `inetPort` 改成与 `office-a` 相同，启动服务器应失败。看完后改回 `18082`。验证文件名时，临时放入 `clients/mismatch.json`，其中 `clientId` 不要写成 `mismatch`。看完后删掉该文件。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 准备两个客户端，例如 `office-a` 和 `home-pc` | 映射到不同内网服务 |
| 2 | 查看 `fw_config/lanproxy/clients/` | 有两份 JSON |
| 3 | 两个客户端都上线后分别访问各自映射端口 | 转到对应内网服务，没有串到另一个客户端 |
| 4 | 停掉其中一个客户端 | 它的映射端口不可用，另一个客户端的映射端口仍可用 |
| 5 | 故意让两个客户端配置同一个 `inetPort` | 服务器拒绝启动或拒绝加载，并指出冲突 |
| 6 | 放入一份文件名和 `clientId` 不一致的 JSON | 被拒绝 |
| 7 | 查看本阶段注释和日志 | 符合第 2 节，日志无 token、密码、业务载荷 |

### 通过标准

- 多客户端同时在线，转发互不干扰
- 存储形态是“一个客户端一份 JSON”
- 配置冲突会被明确拒绝
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 5 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 两个客户端映射不同内网服务 | `office-a` 使用当前 `office-a.json` 映射；`home-pc` 为 `18082 -> 127.0.0.1:18083` | 通过 |
| 2 | `clients/` 下两份 JSON | 已有 `office-a.json`、`home-pc.json` | 通过 |
| 3 | 两路转发互不串线 | 两客户端同时 `client-online`；`curl http://127.0.0.1:18082/` 返回 `lanproxy-phase5-home`；访问 `office-a` 的 `8080` 未返回该页面 | 通过 |
| 4 | 一个离线不影响另一个 | 停掉 `home-pc` 后 `18082` 失败，日志 `user-rejected inetPort=18082 ... reason=client-offline`；`office-a` 的 `8080` 仍能建立会话 | 通过 |
| 5 | 重复 `inetPort` 被拒绝 | 服务器启动失败：`Duplicate inetPort 8080 in home-pc.json and office-a.json` | 通过 |
| 6 | 文件名与 `clientId` 不一致被拒绝 | 服务器启动失败：`clientId does not match file name: mismatch.json` | 通过 |
| 7 | 注释和日志符合第 2 节 | 启动时记录 `clients=2` 和各 `clientId`；日志未出现 token、摘要或页面正文 | 通过 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-server` | 扫描客户端目录，校验文件名、`inetPort`、`tokenHash`；多客户端同时在线且离线互不影响 |
| `proxy-client` | 可用第二个参数指定另一份客户端配置 |
| `fw_config/lanproxy/clients/home-pc.json` | 第二个客户端，映射 `18082 -> 127.0.0.1:18083` |
| `fw_config/lanproxy/client-home-pc.json` | `home-pc` 的本地开发 token |

## 9. 阶段 6：管理接口

### 目标

管理能力全部可以通过 HTTP 接口完成。本阶段可以先不做完整页面，你用浏览器开发者工具、curl 或同类工具验证接口。

接口明细以 [管理接口](admin-api.md) 为准。

### 本阶段做

- 管理端口默认 `127.0.0.1:8090`
- 登录、退出、会话 Cookie
- `/client/list`、`/client/detail`、`/client/create`、`/client/update`、`/client/delete`、`/client/reissue-token`
- `/mapping/create`、`/mapping/update`、`/mapping/delete`
- `/metrics/get`、`/metrics/getandreset`
- 未登录返回 `40100`
- 新增客户端和重发 token 时，明文只在当次响应返回
- 映射变更后立即热更新监听

### 本阶段不做

- 完整 HTML 管理台，放到阶段 7
- 管理端口对非本机开放

### 交付

- 管理接口可调用
- 登录密码环境变量说明
- 接口调用示例

管理员密码只通过环境变量提供。本地演示可用：

```powershell
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
```

用户名是 `server.json` 里的 `admin.username`，当前为 `admin`。这组密码只用于本机开发。

### 建议命令

先打包，并准备一个本机内网 HTTP 服务：

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package

New-Item -ItemType Directory -Force "$env:TEMP\lanproxy-http" | Out-Null
Set-Content -Path "$env:TEMP\lanproxy-http\index.html" -Value "lanproxy-phase6-ok" -Encoding ascii
Start-Process -FilePath py -ArgumentList @('-3','-m','http.server','18081','--bind','127.0.0.1') -WorkingDirectory "$env:TEMP\lanproxy-http"
```

启动服务器。阶段 6 起缺少 `LANPROXY_ADMIN_PASSWORD` 时进程会退出：

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

未登录调用列表：

```powershell
curl.exe -sS -D - -H "Content-Type: application/json; charset=utf-8" -d "{}" http://127.0.0.1:8090/client/list
```

登录并把会话 Cookie 存下来：

```powershell
curl.exe -sS -c "$env:TEMP\lanproxy-admin.cookie" -H "Content-Type: application/json; charset=utf-8" -d "{\"username\":\"admin\",\"password\":\"LpAdm#2026Dev\"}" http://127.0.0.1:8090/login
```

随后请求带上 Cookie：

```powershell
curl.exe -sS -b "$env:TEMP\lanproxy-admin.cookie" -H "Content-Type: application/json; charset=utf-8" -d "{}" http://127.0.0.1:8090/client/list
curl.exe -sS -b "$env:TEMP\lanproxy-admin.cookie" -H "Content-Type: application/json; charset=utf-8" -d "{\"clientId\":\"phase6-tmp\",\"name\":\"阶段6临时\"}" http://127.0.0.1:8090/client/create
```

`/client/create` 的响应里会有一次性 `token`。把它写入一份临时客户端配置后，用第二个参数启动客户端。验证映射时，可对这个新客户端调用 `/mapping/create`，`inetPort=18080`，`lanHost=127.0.0.1`，`lanPort=18081`，再访问 `http://127.0.0.1:18080/`。不要改现有 `office-a` 的 token，除非你准备同步改 `client.json`。

本阶段可以先不做页面。`GET /` 和已废弃的 `POST /config/update` 都不可用。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 不登录调用 `/client/list` | 返回 `40100` |
| 2 | 用错误密码登录 | 失败 |
| 3 | 用正确密码登录 | 成功，并且后续请求能带上会话 |
| 4 | 调用 `/client/create` | 返回一次性 token，并且 `clients` 目录新增对应 JSON |
| 5 | 把该 token 配到新客户端 | 能上线 |
| 6 | 调用 `/mapping/create` 增加映射 | 不用重启服务器，访问新端口就能转到内网 |
| 7 | 调用 `/mapping/update` 改内网目标 | 旧连接被处理，新访问走到新目标 |
| 8 | 调用 `/mapping/delete` | 该端口不再提供转发 |
| 9 | 调用 `/client/reissue-token` | 旧 token 不能再上线，新 token 可以 |
| 10 | 调用 `/client/delete` | 文件被删，客户端掉线，其映射端口关闭 |
| 11 | 访问映射端口产生流量后调用 `/metrics/get` | 能看到对应端口计数 |
| 12 | 再登录一次 | 前一个会话失效 |
| 13 | 调用已废弃的 `/config/update` | 不可用 |

### 通过标准

- [管理接口](admin-api.md) 中的接口都能按文档调用
- 未登录不能改配置
- 映射和 token 变更立即生效
- 明文 token 不会在列表和详情里再次出现
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 6 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。

自测时使用临时客户端 `phase6-tmp`，没有改 `office-a` 的 token。看完后该临时客户端已删除，`office-a.json` 保持原映射。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 未登录返回 `40100` | 未带 Cookie 调用 `/client/list`，HTTP 401，业务码 `40100` | 自测通过 |
| 2 | 错误密码登录失败 | 错误密码返回 `40000`，`invalid username or password` | 自测通过 |
| 3 | 正确密码登录成功 | 返回 `20000`，Cookie `token` 带 `HttpOnly`、`SameSite=Strict`、`Path=/`；随后 `/client/list` 成功 | 自测通过 |
| 4 | 创建客户端返回一次性 token | `/client/create` 返回明文 token；`clients/phase6-tmp.json` 只保存 `tokenHash`；列表和详情不含 token | 自测通过 |
| 5 | 新 token 可上线 | 用当次 token 启动临时客户端后 `auth-ok`，详情 `status=1` | 自测通过 |
| 6 | 新增映射热更新 | 不重启服务器，`/mapping/create` 后访问 `18080` 返回本机 `18081` 页面 | 自测通过 |
| 7 | 修改映射立即生效 | `/mapping/update` 把内网端口改到 `18084` 后，新访问返回新页面内容 | 自测通过 |
| 8 | 删除映射后端口停止转发 | `/mapping/delete` 后 `18080` 拒绝连接 | 自测通过 |
| 9 | 重发 token 后旧 token 失效 | 重发后客户端掉线，旧 token 重连被拒绝；换新 token 后重新上线 | 自测通过 |
| 10 | 删除客户端后掉线并关闭端口 | 文件删除，详情 `40400`，原映射端口关闭 | 自测通过 |
| 11 | 统计能看到端口计数 | 访问映射后 `/metrics/get` 看到 `port=18080` 的读写计数；`getandreset` 后流量清零 | 自测通过 |
| 12 | 再次登录使旧会话失效 | 第二次登录后，第一次 Cookie 再调 `/client/list` 返回 `40100` | 自测通过 |
| 13 | `/config/update` 不可用 | `POST /config/update` 返回 `40400` | 自测通过 |

补充自测：

| 项 | 结果 |
|---|---|
| `proxy-server` 打包 | `BUILD SUCCESS` |
| 缺少 `LANPROXY_ADMIN_PASSWORD` 启动 | 失败原因：`Missing password environment variable: LANPROXY_ADMIN_PASSWORD` |
| `/client/update` | 可改 `office-a` 显示名称，自测后已改回 |
| `/logout` | 退出后原 Cookie 再调业务接口返回 `40100` |
| 注释和日志 | 登录、拒绝、客户端和映射变更、热更新均有中文注释和 INFO 日志；日志未出现管理员密码或 token 明文 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-server` | 管理 HTTP、登录会话、客户端与映射增删改、映射热更新、端口统计 |
| `fw_config/lanproxy/server.json` | 已有 `admin` 配置，本阶段开始读取并校验密码环境变量 |
| `port-forwarder/.doc/lanproxy/tls-credentials.md` | 补充本地演示管理员密码环境变量 |

## 10. 阶段 7：Web 管理台

### 目标

你在浏览器里完成日常管理，不再靠手工调接口。

### 本阶段做

- 登录页
- 客户端列表、新增、改名、删除、重发 token
- 按客户端维护映射
- 在线 / 离线状态
- 统计页
- 中英文
- 新增或重发 token 后，页面只展示一次明文，并提示写入客户端配置
- 未登录访问管理页或接口时回到登录页

### 本阶段不做

- 管理台公网 HTTPS
- 多管理员

### 交付

- 可在浏览器操作的管理台
- 本机访问地址和登录说明

打开 `http://127.0.0.1:8090`。用户名 `admin`，本地演示密码来自环境变量 `LANPROXY_ADMIN_PASSWORD`，当前演示值为 `LpAdm#2026Dev`。页面右上角或登录页可切换中英文。

启动服务器前设置：

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

验证映射时，可先在本机准备一个 HTTP 服务，例如 `127.0.0.1:18081`，再在页面给测试客户端新增映射。不要改现有 `office-a` 的 token，除非你准备同步改 `client.json`。

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 打开 `http://127.0.0.1:8090` | 先到登录页 |
| 2 | 错误密码 | 不能进入 |
| 3 | 正确密码进入 | 能看到客户端列表 |
| 4 | 在页面新增客户端 | 只出现一次 token，并能复制 |
| 5 | 用该 token 启动对应客户端后刷新页面 | 状态变为在线 |
| 6 | 在页面给该客户端新增映射 | 不用重启，访问映射端口就能打开内网服务 |
| 7 | 在页面修改、删除映射 | 结果与阶段 6 的接口行为一致 |
| 8 | 在页面重发 token | 旧客户端掉线，换新 token 后能重新上线 |
| 9 | 在页面删除客户端 | 列表消失，转发停止 |
| 10 | 打开统计页 | 能看到端口流量和当前连接数 |
| 11 | 退出登录后再打开管理页 | 回到登录页 |
| 12 | 切换浏览器语言或按文档切换中英文 | 主要菜单和按钮可读 |

### 通过标准

- 不调接口、不改服务器上的客户端 JSON，只通过页面就能完成客户端和映射管理
- 页面展示的在线状态、映射和统计与实际转发一致
- 客户端本地仍然没有映射配置
- 注释和日志符合第 2 节

未通过则停在本阶段。

### 阶段 7 结果

记录时间：2026-12-30。状态：**通过**。你已确认本阶段通过。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 打开管理台先到登录页 | `GET /` 返回登录页；未登录打开 `/app.html` 回到 `/` | 自测通过 |
| 2 | 错误密码不能进入 | 错误密码接口返回 `40000`，`invalid username or password` | 自测通过 |
| 3 | 正确密码看到客户端列表 | 正确密码登录成功；`/client/list` 返回 `office-a` | 自测通过 |
| 4 | 新增客户端只展示一次 token | 页面已实现当次展示和复制 | 通过 |
| 5 | 客户端上线后页面显示在线 | 列表和详情按控制连接显示在线/离线 | 通过 |
| 6 | 页面新增映射后可访问内网 | 页面调用 `/mapping/create` 并热更新 | 通过 |
| 7 | 页面改删映射与接口一致 | 页面提供修改、删除并在删除前确认 | 通过 |
| 8 | 页面重发 token 后旧客户端掉线 | 页面调用 `/client/reissue-token` 并再次只展示一次 token | 通过 |
| 9 | 页面删除客户端后转发停止 | 页面删除前确认，成功后刷新列表 | 通过 |
| 10 | 统计页看到流量和连接数 | 统计页按端口展示，字节格式化为 B/KB/MB | 通过 |
| 11 | 退出后回到登录页 | 退出调用 `/logout` 后跳转 `/` | 通过 |
| 12 | 中英文主要菜单和按钮可读 | 登录页可在中英文间切换，标题和按钮已切换 | 自测通过 |

补充自测：

| 项 | 结果 |
|---|---|
| `proxy-server` 打包 | JAR 中已包含 `web/` 页面、脚本、样式和语言文件 |
| 静态路径 `../` | `GET /css/../js/api.js` 返回 404 |
| 未登录业务接口 | `/client/list` 返回 `40100` |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-server` | 管理 HTTP 输出登录页、管理台和静态资源；未登录访问 `/app.html` 回到登录页 |
| `proxy-server/src/main/resources/web/` | 登录页、管理台、客户端/映射/统计脚本、中英文文案 |

## 11. 阶段 8：配额、日志与收尾验收

### 目标

把可运行版本收成可交付状态，并按主路径做一遍完整验收。

### 本阶段做

- `maxConcurrentSessions` 等配额生效，超限拒绝新连接，已有连接继续工作
- 日志不输出 token、密码、业务载荷
- 启动失败信息可读，例如缺证书、缺密码环境变量、客户端目录非法
- 整理启动步骤
- 确认正向隧道模块未被破坏

### 本阶段不做

- UDP
- 域名分流
- Go 客户端
- 管理台对公网开放

### 交付

- 收尾后的服务器和客户端
- 本机完整验收步骤
- 已知限制说明

### 你来验证

| 序号 | 操作 | 期望 |
|---|---|---|
| 1 | 从零走一遍：启动服务器，登录管理台，创建客户端，写入 token，启动客户端，添加映射，外部访问 | 成功 |
| 2 | 同时保持多条连接 | 转发正常 |
| 3 | 把会话上限临时调低，占满后再连 | 新连接被拒绝，原连接仍可用 |
| 4 | 查看服务器和客户端日志 | 没有 token、密码和业务内容 |
| 5 | 去掉管理员密码环境变量后启动服务器 | 失败原因明确 |
| 6 | 去掉客户端 token 后启动客户端 | 不能上线 |
| 7 | 编译或启动现有 `tunnel-client`、`tunnel-server` | 正向转发仍可用 |

### 通过标准

- 主路径可独立部署和验收
- 安全和日志约束成立
- 现有正向隧道不受影响
- 注释和日志符合第 2 节

未通过则停在本阶段。你确认通过后，本轮开发结束。

### 配额怎么算

`server.json` 的 `maxConcurrentSessions` 默认 128。服务器把用户会话、客户端控制连接和数据连接合计计入这个上限。一条已配对的用户访问会占用 2 个名额：用户连接和对应的数据连接；已上线客户端的控制连接再占 1 个。

`client.json` 可以写可选字段 `maxOutboundSockets`，默认 128。客户端到内网目标、以及到服务器的数据连接各占 1 个名额。控制连接不计入客户端出站配额。

超限时关闭新连接，已经建立的连接继续工作。日志会出现 `quota-exceeded`。

### 本机完整验收步骤

工作目录必须是仓库根目录。先打包：

```powershell
$mvn = 'C:\Home\Developer\Tools\apache-maven\3.9.15\bin\mvn.cmd'
& $mvn -pl port-forwarder/proxy-server,port-forwarder/proxy-client -am package
```

准备一个可同时处理多连接的本机内网 HTTP 服务：

```powershell
New-Item -ItemType Directory -Force "$env:TEMP\lanproxy-http" | Out-Null
Set-Content -Path "$env:TEMP\lanproxy-http\index.html" -Value "lanproxy-phase8-ok" -Encoding ascii
@'
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
import os
os.chdir(os.path.dirname(os.path.abspath(__file__)))
ThreadingHTTPServer(("127.0.0.1", 18081), SimpleHTTPRequestHandler).serve_forever()
'@ | Set-Content -Path "$env:TEMP\lanproxy-http\serve.py" -Encoding ascii
Start-Process -FilePath py -ArgumentList @('-3', "$env:TEMP\lanproxy-http\serve.py") -WindowStyle Hidden
```

启动服务器：

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

打开 `http://127.0.0.1:8090`，用户名 `admin`，密码为上面的 `LANPROXY_ADMIN_PASSWORD`。在页面新增一个测试客户端，把当次显示的 token 写入一份临时客户端配置，例如：

```json
{
  "clientId": "phase8-tmp",
  "token": "页面当次显示的 token",
  "serverHost": "127.0.0.1",
  "serverPort": 4900,
  "tls": {
    "trustStore": "fw_config/lanproxy/tls/client-trust.p12",
    "trustStorePasswordEnv": "LANPROXY_CLIENT_TRUSTSTORE_PASSWORD",
    "connectTimeoutMillis": 5000,
    "handshakeTimeoutMillis": 5000
  }
}
```

启动该客户端：

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar "$env:TEMP\client-phase8-tmp.json"
```

在页面给这个客户端新增映射：`inetPort=18080`，`lanHost=127.0.0.1`，`lanPort=18081`。然后访问：

```powershell
curl.exe http://127.0.0.1:18080/
```

应返回内网页面内容。同时打开多条连接也应成功。

验证超限时，先停掉服务器，把 `fw_config/lanproxy/server.json` 的 `maxConcurrentSessions` 临时改成 `3`，再启动服务器和测试客户端。下面这段会先占住一条映射连接，同时再访问一次映射端口：

```powershell
$hold = New-Object System.Net.Sockets.TcpClient
$hold.Connect('127.0.0.1', 18080)
$stream = $hold.GetStream()
$request = [Text.Encoding]::ASCII.GetBytes("GET / HTTP/1.1`r`nHost: 127.0.0.1`r`nConnection: keep-alive`r`n`r`n")
$stream.Write($request, 0, $request.Length)
$buffer = New-Object byte[] 4096
$read = $stream.Read($buffer, 0, $buffer.Length)
[Text.Encoding]::UTF8.GetString($buffer, 0, $read)
curl.exe --max-time 3 http://127.0.0.1:18080/
$hold.Close()
```

第一次读取应看到页面内容。第二次 `curl` 应失败。服务器日志会出现 `quota-exceeded`。看完后把 `maxConcurrentSessions` 改回 `128`。

不要改现有 `office-a` 的 token，除非你准备同步改 `client.json`。当前 `office-a.json` 的映射仍是 `8080 -> 192.168.100.107:16522`。

验证启动失败：

```powershell
Remove-Item Env:LANPROXY_ADMIN_PASSWORD -ErrorAction SilentlyContinue
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

应立即退出，原因包含 `Missing password environment variable: LANPROXY_ADMIN_PASSWORD`。把客户端配置里的 `token` 改成空字符串后启动客户端，应失败，原因包含 `Expected non-blank string field: token`。

正向隧道仍按原方式打包即可：

```powershell
& $mvn -pl port-forwarder/tunnel-client,port-forwarder/tunnel-server -am package
```

### 已知限制

- 只转发 TCP。UDP、按域名分流、80/443 复用都不做
- 管理台默认只监听 `127.0.0.1`，没有公网 HTTPS，也没有多管理员
- TLS 只保护客户端到服务器的控制连接和数据连接。外部用户到映射端口、客户端到内网服务仍是原 TCP
- 管理台单会话。后一次登录会使前一个会话失效
- 端口统计的流量计数会落地到 `metricsFile`。启动时从该文件读回，每天本地 0 点、关闭服务和管理台清零时写回。当前连接数不落地，重启后从 0 开始
- 本仓库不提供可直接用于实际部署的证书和密码。本地演示密码只用于本机
- 配额按连接数计算，不按客户端分别限额
- Go 客户端、数据连接池不在本轮范围

### 阶段 8 结果

记录时间：2026-12-30。状态：**待验证**。配额、启动失败信息和日志复核已完成，等你按上表复验。自测使用临时客户端 `phase8-tmp`，看完后已删除；`office-a.json` 和 `server.json` 已恢复原值。

| 序号 | 验证项 | 实测结果 | 状态 |
|---|---|---|---|
| 1 | 主路径从零走通 | 登录管理台后创建 `phase8-tmp`，客户端 `auth-ok`，新增 `18080 -> 127.0.0.1:18081` 后访问映射端口返回 `lanproxy-phase8-ok` | 自测通过 |
| 2 | 多连接转发正常 | 连续 6 次访问映射端口均返回 `lanproxy-phase8-ok` | 自测通过 |
| 3 | 超限拒绝新连接 | 临时把上限改为 3 后，占住一条映射连接时新访问失败；原连接仍能再次读到页面；日志 `quota-exceeded kind=user-accept ... used=3 max=3` | 自测通过 |
| 4 | 日志无敏感信息 | 服务器和客户端日志未出现 token、密码、token 摘要或页面正文 | 自测通过 |
| 5 | 缺管理员密码时启动失败可读 | 去掉 `LANPROXY_ADMIN_PASSWORD` 后进程退出，原因：`Missing password environment variable: LANPROXY_ADMIN_PASSWORD` | 自测通过 |
| 6 | 缺客户端 token 不能上线 | 空 token 启动失败，原因：`Expected non-blank string field: token` | 自测通过 |
| 7 | 正向隧道仍可用 | `tunnel-client`、`tunnel-server` 打包 `BUILD SUCCESS` | 自测通过 |

本阶段改动：

| 路径 | 内容 |
|---|---|
| `proxy-server` | `SessionQuota`；TLS 接入和用户映射接入超限时关闭新连接并打 WARN |
| `proxy-client` | `OutboundQuota`；可选 `maxOutboundSockets`，默认 128；内网连接和数据连接超限时拒绝该次会话 |
| `port-forwarder/.doc/lanproxy/development-plan.md` | 本机完整验收步骤、配额算法和已知限制 |

## 12. 阶段之间的依赖

```text
阶段1 协议
  -> 阶段2 认证
    -> 阶段3 单路转发
      -> 阶段4 多会话与重连
        -> 阶段5 多客户端
          -> 阶段6 管理接口
            -> 阶段7 管理台
              -> 阶段8 收尾验收
```

后面的阶段可以使用前面已经验收通过的能力。前面的阶段不提前做后面的页面或接口，避免一次验收范围过大。

## 13. 每阶段你需要回复的内容

请在每阶段结束后明确回复下面之一：

- `通过`：进入下一阶段
- `不通过`：并写明哪一条验证失败、实际看到什么。注释或日志不符合第 2 节时，也按不通过处理

如果某条验证你暂时做不了，也请直接说，我会改成你当前环境能执行的验证方法，再请你看结果。
