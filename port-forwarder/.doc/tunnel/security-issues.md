# port-forwarder 安全问题记录

Docker 部署复核见 [§6](#6-docker-compose-部署-tunnel-server)。下面第 1 至第 5 节是 2026-12-18 的隧道协议复核，其中部分问题此后已按对应方案修复，部署时仍需确认实际配置。监听方向、本地口暴露和管理口绑定见 [通讯端口方向安全问题](port-direction/README.md)。

复核日期：2026-12-18。范围：`forword.fix` 分支 `9f62fe9` 上的 tunnel-client → tunnel-server 隧道、目标连接和密钥与日志配置。结论来自源码及 Git 跟踪状态；未验证部署环境的端口暴露范围、实际密钥或日志留存情况。

**结论：当前实现不适合直接对不可信网络开放。** 主要问题不只是算法强度，还包括客户端身份验证和密钥管理。只替换 AES 模式或加长 RSA 密钥不能解决这些问题。

**设计约定：** 受信客户端可自行指定转发目标，不设置目标白名单，也不按客户端限制目标地址或端口。信任边界设在 tunnel-server 入口：仅受信客户端可以使用隧道。

## 1. 严重：tunnel-server 不验证客户端身份

- `tunnel-server/ServerReader.java` 在没有认证客户端身份的情况下，使用请求帧中的 `host`、`port` 建立出站连接。`Message.checkKey()` 只检查消息 ID 与校验字节是否匹配，不使用密钥，不能证明发送方身份。
- `tunnel-server/AppLoader.java` 只从 `host` 配置读取端口。底层 `SocketServer` 使用 `new ServerSocket(port)`，未限定绑定地址；配置 `127.0.0.1` 不代表 tunnel-server 只在回环接口监听。可达性仍取决于实际部署的防火墙与网络配置。
- **影响**：能连接 tunnel-server 的未授权客户端可能借 tunnel-server 访问它可达的内部服务。
- **整改**：让 tunnel-server 显式绑定所需接口，并限制可连接来源；在解析转发请求或建立出站连接前验证客户端身份。未通过认证的连接不进入转发流程。
- **修复方案**：[tunnel-server 客户端身份验证（TLS 1.3 mTLS）](solutions/hub-client-authentication-solution.md)。

## 2. 严重：回程流量对持有公钥的一方不保密

`utils.socket/.../Security.java` 在 tunnel-server 侧使用 RSA 私钥处理回程 AES 密钥，tunnel-client 侧用公钥恢复。公钥不具有保密属性，因此能看到回程流量且持有公钥的一方可以恢复回程明文。增大 RSA 密钥长度也不会改变这个设计缺陷。应以 TLS 1.3 的会话加密替换两方向的自定义加解密。

- **修复方案**：[tunnel-server 回程流量保密：由 mTLS 保护双向流量，移除内层自定义 RSA/AES](solutions/hub-return-traffic-confidentiality-solution.md)。
- **修复状态**：代码已支持 `tls-v2`，部署时须在两端显式启用。`legacy-v1` 在关闭 TLS 时仍存在上述问题；开启 mTLS 的旧模式则由外层 TLS 保护该链路。

## 3. 严重：默认私钥已进入 Git 历史，生成工具还会打印私钥

- **原问题**：默认 `key.pri` 曾被提交到 Git；`Security.java` 还含有示例私钥，旧的 `Security.keyGenerator()` 会将生成的私钥写入 INFO 日志。
- **代码已修复**：从当前版本删除默认密钥对、源码中的示例密钥和旧生成入口；两端仓库示例均使用 `tls-v2`。历史密钥路径和本地兼容密钥目录已加入 Git 忽略规则。新部署使用 [TLS 凭据](hub-mtls-credentials.md)。
- **已有部署仍需处置**：按已泄露处理曾入库或写入日志的私钥。两端迁移到 `tls-v2` 后停用旧密钥；暂留 `legacy-v1` 则同步轮换两端配对密钥。检查旧日志、归档及副本的访问范围。此次不重写 Git 历史；即使清理历史，也不能替代轮换。

## 4. 高：加密强度不足，报文缺少完整性保护

`legacy-v1` 的 `Security.java` 固定将 RSA 密钥块按 64 字节解析，对应 512 位 RSA；转发路径未给 `AesCipher` 设置 IV，实际使用 `AES/ECB/PKCS5Padding`。密文没有认证标签，目标地址等帧字段也不受内层协议的密码学完整性保护。

建议用 TLS 1.3 双向认证（mTLS）替换自定义隧道，校验服务端身份和客户端证书，将完整应用帧放在 TLS 通道内，保护目标地址和载荷不被篡改。迁移完成后关闭旧协议入口。

- **修复方案**：[tunnel-server 加密强度与报文完整性修复方案](solutions/hub-frame-integrity-solution.md)。
- **修复状态**：`tls-v2` 已由 TLS 1.3 保护完整帧，仓库示例已启用；实际部署需确认两端已切换，并关闭无 mTLS 的旧入口。

## 5. 高：默认日志配置允许输出业务明文

两端模块的 `logback.xml` 将转发包设为 `DEBUG`，仓库配置默认 `outputMode: logs`。收发路径会把部分明文以十六进制写入控制台和滚动日志。十六进制不是脱敏，实际影响取决于部署日志配置和所转发的数据。

建议删除载荷预览，日志只记录长度、连接标识和错误类别等必要元数据。如果部署曾输出明文，检查现有日志和归档的访问范围与留存。

- **修复状态**：tunnel-client 与 tunnel-server 的转发日志均已移除载荷十六进制预览，适用于两个协议版本；历史日志不受此改动影响。

## 整改与验收

1. **先收敛风险**：限制 tunnel-server 的绑定地址与访问来源，停用或轮换复用的仓库密钥，关闭业务明文日志。
2. **再替换协议**：tunnel-client 和 tunnel-server 使用 TLS 1.3 mTLS；受信客户端继续自行指定目标，不回退到旧隧道。
3. **验收**：受信客户端可转发到自行指定的、tunnel-server 可达的目标，无需预先登记；无证书或证书不受信的客户端不能触发出站连接；tunnel-server 仅在配置的接口监听，旧密钥失效，日志不含私钥或业务载荷。

## 6. Docker Compose 部署 tunnel-server

复核日期：2026-12-22。范围：`port-forwarder/.doc/tunnel/cmd/docker/docker-compose.yml`、`.env.example`，以及 [tunnel-server-docker-compose.md](tunnel-server-docker-compose.md) 中的部署说明。对照了当前 `tunnel-server` 的监听、双向 TLS 和出站连接实现。未检查实际部署机的防火墙、文件权限、已安装镜像或正在使用的证书。

**结论：这份 Compose 配置比默认容器收敛，适合作为内网 tunnel-server 的起点，但还不能直接视为已加固。** 容器没有获得 `privileged`、`docker.sock` 或宿主机根目录。剩余风险主要在进程权限、`30010` 的暴露范围、密钥库密码的可见性，以及受信客户端可指定任意转发目标。

**设计约定仍适用：** 受信客户端自行指定转发目标，tunnel-server 不设置目标白名单。信任边界在 tunnel-server 入口。部署加固不能替代对 tunnel-client 证书和客户端主机的保护。

### 6.1 已有的限制

- 未启用 `privileged`，未挂载 Docker socket，未使用宿主机网络或进程命名空间。
- 容器根文件系统为只读，`/tmp` 使用 tmpfs。
- `tunnel-server.jar` 和 `fw_config` 以只读方式挂载，且 `create_host_path: false`。
- 当前示例使用 `tls-v2`。tunnel-server 要求客户端证书，未通过双向 TLS 的连接不会进入转发。
- `.env` 已被该目录的 `.gitignore` 忽略。

这些限制降低了容器被改写、以及从容器直接操作 Docker 的机会。它们不阻止已进入容器的进程读取已挂载的证书和进程环境变量。

### 6.2 高：容器内进程以 root 运行，且未收紧 capabilities

Compose 没有设置 `user`。官方 `eclipse-temurin:21-jre` 在未改用户时以 root 运行。配置也没有 `cap_drop`，没有 `security_opt: [no-new-privileges:true]`。

- **影响**：`tunnel-server` 若被利用并拿到 shell，攻击者在容器内是 root。这还不是宿主机 root，但比非特权用户更容易继续利用容器运行时或内核问题。
- **整改**：用非 root 用户运行 Java，并确认该用户能读取只读挂载的 JAR、配置和证书。丢掉不需要的 capabilities，加上 `no-new-privileges`。`/tmp` 可再限制为 `noexec,nosuid,nodev`。

### 6.3 高：`30010` 发布到宿主机所有地址

`ports` 为 `"30010:30010"`，Docker 默认监听宿主机全部接口。部署说明也写明默认发布到所有接口。容器内 `response.json` 的 `bindAddress` 为 `0.0.0.0`，这是端口映射所需要的；真正决定外部能否连上的是宿主机映射和防火墙。

- **影响**：能访问该端口的主机都可以发起 TLS 握手。挡住未授权转发的是客户端证书，不是端口映射本身。证书校验失败前，端口仍暴露在网络上。
- **整改**：只允许固定来源访问 `30010`。若 tunnel-client 与 tunnel-server 在同一台机器，改为 `"127.0.0.1:30010:30010"`。公网或不可信网络上必须用防火墙或安全组限制来源。

### 6.4 高：密钥库密码进入容器环境变量，证书对容器内进程可读

`FW_RESPONSE_KEYSTORE_PASSWORD` 和 `FW_RESPONSE_TRUSTSTORE_PASSWORD` 由 Compose 从 `.env` 注入容器环境。`response.p12` 与 `response-trust.p12` 通过只读挂载进入容器。

- **影响**：能执行 `docker inspect` 的账号可以看到这两个密码。容器内拿到 shell 后，也可以读取环境变量和 PKCS#12 文件，从而取出 tunnel-server 私钥。只读挂载防止改文件，不防止读取。
- **整改**：`.env`、`response.p12` 和 `response-trust.p12` 在宿主机上仅允许部署用户读取。不要使用 `.env.example` 中的 Demo 密码。限制谁能访问 Docker。密码轮换后同时更新 `.env` 和证书库。

### 6.5 高：受信 tunnel-client 可让 tunnel-server 连接其指定的任意目标

`tunnel-server/ServerReader.java` 在双向 TLS 完成之后，按请求帧中的 `host` 和 `port` 建立出站 TCP 连接。当前实现没有目标地址白名单，这与上文设计约定一致。

- **影响**：tunnel-client 的客户端证书或 tunnel-client 进程失守后，持有者可以让 tunnel-server 连接 tunnel-server 网络可达的地址，包括宿主机所在内网和其他容器网络。Docker 默认允许这种出站访问。
- **整改**：不改变“受信客户端自选目标”的约定时，重点保护 tunnel-client 证书、私钥和密码，并限制 tunnel-server 主机能路由到的网络。部署目录只放入 `response.json`、`response.p12` 和 `response-trust.p12`，不要把仓库里的 `request.json` 一并挂进容器；其中的目标地址会变成容器内可读信息。

### 6.6 中：镜像标签未固定，也没有资源上限

`image` 为 `eclipse-temurin:21-jre`，标签会随上游更新。Compose 没有内存、CPU 或进程数限制。

- **影响**：重新拉取时运行环境可能变化。异常连接或故障可能占满宿主机资源。
- **整改**：固定到明确版本或 digest，并安排更新。按部署规模设置 `mem_limit`、`cpus` 和 `pids_limit`。

### 6.7 中：部署文档中的端口与当前配置不一致

`docker-compose.yml` 和仓库中的 `fw_config/tunnel/response.json` 使用端口 `30010`。`tunnel-server-docker-compose.md` 仍写容器内端口保持 `8282`，并把 `8282` 写成默认端口。Compose 注释里的本机映射示例也还是 `8282`。

- **影响**：按文档改配置时，可能把监听端口、映射端口和 `request.json` 的 `host` 改得不一致，导致服务不可达，或误以为仍在使用旧端口。
- **整改**：部署文档、Compose 注释和实际 `response.json` 使用同一端口。证书 SAN 仍须匹配 `request.json` 里 `host` 的主机部分。

### 6.8 部署时的检查

1. `30010` 不对不可信网络开放，来源地址已限制。
2. 容器以非 root 用户运行，并已加上 capability 与 `no-new-privileges` 限制。
3. `.env` 和 PKCS#12 文件权限仅部署用户可读，密码不是 Demo 值。
4. 部署用的 `fw_config` 只包含 tunnel-server 运行所需文件。
5. tunnel-client 与 tunnel-server 均为 `tls-v2`，客户端证书只发给受信的 tunnel-client。
6. 镜像版本已固定，宿主机和 Docker 保持更新。
