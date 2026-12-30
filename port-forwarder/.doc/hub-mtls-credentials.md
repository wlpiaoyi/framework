# tunnel-server 双向 TLS：生成证书和密码

本文使用 JDK 21 自带的 `keytool`，为一组 tunnel-client 和 tunnel-server 分别生成自签名证书，两端只信任对方的证书。不需要先搭建 CA；如果有多台 tunnel-client，可以改用专用于客户端认证的 CA，并为每台 tunnel-client 单独签发证书。

以下命令使用 PowerShell。`$TlsDir` 是生成目录：`'tls'` 表示当前目录下的 `tls`，而仓库配置示例从仓库根目录读取 `fw_config/forwarding/tls/`。部署时让生成目录与配置一致；不要覆盖正在使用的凭据。仓库示例使用 `tls-v2`，只需要 TLS 凭据。兼容旧协议时，TLS 凭据仍用于通道保护，不能当作 `publicKey` / `privateKey`。

## 1. 生成密码

```powershell
$TlsDir = 'tls'
New-Item -ItemType Directory -Force $TlsDir | Out-Null

function New-StorePassword {
    $bytes = New-Object byte[] 24
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
        [Convert]::ToBase64String($bytes)
    } finally {
        $rng.Dispose()
    }
}

$env:FW_REQUEST_KEYSTORE_PASSWORD    = New-StorePassword
$env:FW_REQUEST_TRUSTSTORE_PASSWORD  = New-StorePassword
$env:FW_RESPONSE_KEYSTORE_PASSWORD  = New-StorePassword
$env:FW_RESPONSE_TRUSTSTORE_PASSWORD = New-StorePassword
```

密码只需生成一次。保存到密码管理器或部署密钥存储，之后启动时注入原值；重新生成的密码无法打开已有文件。`$env:` 设置只对当前 PowerShell 及其子进程生效。JSON 里的 `keyStorePasswordEnv` 和 `trustStorePasswordEnv` 填的是变量名，不是密码。

要查看已经生成的密码，在**原来的 PowerShell 窗口**单独执行以下命令；只读取现有值，不会重新生成：

```powershell
"FW_REQUEST_KEYSTORE_PASSWORD=$env:FW_REQUEST_KEYSTORE_PASSWORD"
"FW_REQUEST_TRUSTSTORE_PASSWORD=$env:FW_REQUEST_TRUSTSTORE_PASSWORD"
"FW_RESPONSE_KEYSTORE_PASSWORD=$env:FW_RESPONSE_KEYSTORE_PASSWORD"
"FW_RESPONSE_TRUSTSTORE_PASSWORD=$env:FW_RESPONSE_TRUSTSTORE_PASSWORD"
```

只调试 tunnel-server 时，复制最后两个值到 IDE 的环境变量即可。如果等号后为空，说明当前终端没有保存该值；请找回原密码，不要再生成密码去打开已有 `.p12`。不要分享或提交终端输出。

## Demo：用自定义密码生成本地测试凭据

下面用固定的演示密码代替 `New-StorePassword`，在系统临时目录里生成文件，不会覆盖仓库已有的 `.p12`。请在新开的 PowerShell 窗口执行，避免替换当前终端里的正式密码。演示密码不要用于实际部署。

```powershell
$TlsDir = 'tls'
New-Item -ItemType Directory -Path $TlsDir | Out-Null

$env:FW_REQUEST_KEYSTORE_PASSWORD    = 'H#HFI127%#jdg'
$env:FW_REQUEST_TRUSTSTORE_PASSWORD  = 'hfIW&46vdREfLO'
$env:FW_RESPONSE_KEYSTORE_PASSWORD   = 'Nfi*&ad457FGqi'
$env:FW_RESPONSE_TRUSTSTORE_PASSWORD = 'Rifj$h*3fUzmY90'
```

接着执行第 2 节的 **tunnel-client** 生成命令和第 3 节的导出及导入命令。不要重新执行第 1 节，也不用再生成 tunnel-server 证书。四个 `.p12` 都在 `$TlsDir`；要用它们做本机联调，将两端 JSON 中的证书库路径指向该目录，`request.json` 的 `host` 使用 `127.0.0.1:8282`。在设置了变量的 PowerShell 中用 `Start-Process` 分别启动两个 JAR，或在 IDE 的两个运行配置中分别填入对应变量。

**如果 `.p12` 已经生成，只是在 Debug 时缺少环境变量，不用重新生成。** 在 IntelliJ IDEA 打开 tunnel-server 的运行配置，进入 Environment variables。若两个文件都是用上述 Demo 密码生成的，填写两条：

```text
FW_RESPONSE_KEYSTORE_PASSWORD=Nfi*&ad457FGqi
FW_RESPONSE_TRUSTSTORE_PASSWORD=Rifj$h*3fUzmY90
```

如果只有 `response.p12` 使用了 Demo 密码，第二条仍要填 `response-trust.p12` 的实际密码。保存后重新启动 Debug。`response.json` 的 `tls` 中仅填写环境变量**名**：

```json
"keyStorePasswordEnv": "FW_RESPONSE_KEYSTORE_PASSWORD",
"trustStorePasswordEnv": "FW_RESPONSE_TRUSTSTORE_PASSWORD"
```

`Missing password environment variable: Nfi*&ad457FGqi` 表示把密码值写进了 JSON 的 `keyStorePasswordEnv`；改回变量名，再把密码值填入 IDE。若报的是 `Missing password environment variable: FW_RESPONSE_KEYSTORE_PASSWORD`，则是启动的 JVM 没收到该变量。已打开的 IDE 不会自动继承另一个 PowerShell 中刚设置的 `$env:`。

## 2. 生成两端私钥和证书

tunnel-server 证书的 SAN 取 `request.json` 中 `host` 的主机部分，不含端口。下面以 `aig.portfoword.com:30010` 为例。同机测试时，若 `host` 改为 `127.0.0.1:8282`，将 tunnel-server 证书的 `SAN=dns:aig.portfoword.com` 改为 `SAN=ip:127.0.0.1`。程序读取的是 `host`，不是 `host1`。

```powershell
keytool -genkeypair -alias hub -keyalg EC -groupname secp256r1 -validity 3650 `
  -dname 'CN=aig.portfoword.com' -ext 'SAN=dns:aig.portfoword.com' -ext 'EKU=serverAuth' `
  -storetype PKCS12 -keystore "$TlsDir/response.p12" `
  -storepass:env FW_RESPONSE_KEYSTORE_PASSWORD

keytool -genkeypair -alias request -keyalg EC -groupname secp256r1 -validity 3650 `
  -dname 'CN=port-forwarder-request' -ext 'EKU=clientAuth' `
  -storetype PKCS12 -keystore "$TlsDir/request.p12" `
  -storepass:env FW_REQUEST_KEYSTORE_PASSWORD
```

## 3. 导出公开证书，建立信任库

```powershell
keytool -exportcert -rfc -alias hub -keystore "$TlsDir/response.p12" `
  -storepass:env FW_RESPONSE_KEYSTORE_PASSWORD -file "$TlsDir/response.crt"

keytool -exportcert -rfc -alias request -keystore "$TlsDir/request.p12" `
  -storepass:env FW_REQUEST_KEYSTORE_PASSWORD -file "$TlsDir/request.crt"

keytool -importcert -noprompt -alias hub -file "$TlsDir/response.crt" `
  -storetype PKCS12 -keystore "$TlsDir/request-trust.p12" `
  -storepass:env FW_REQUEST_TRUSTSTORE_PASSWORD

keytool -importcert -noprompt -alias request -file "$TlsDir/request.crt" `
  -storetype PKCS12 -keystore "$TlsDir/response-trust.p12" `
  -storepass:env FW_RESPONSE_TRUSTSTORE_PASSWORD
```

若在不同机器分别生成，**只交换 `.crt` 公开证书**。导入前，用 `keytool -printcert -file <证书路径>` 查看 SHA-256 指纹，与发送端通过可信渠道提供的指纹核对。不要交换包含私钥的 `request.p12` 或 `response.p12`。

## 4. 部署和检查

- **tunnel-client**：部署 `request.p12` 和 `request-trust.p12`，为进程注入 `FW_REQUEST_KEYSTORE_PASSWORD`、`FW_REQUEST_TRUSTSTORE_PASSWORD`。
- **tunnel-server**：部署 `response.p12` 和 `response-trust.p12`，为进程注入 `FW_RESPONSE_KEYSTORE_PASSWORD`、`FW_RESPONSE_TRUSTSTORE_PASSWORD`。
- 文件路径相对于进程工作目录。跨机器部署时，确认 tunnel-server 的 `bindAddress` 能被 tunnel-client 访问，实际对外 TCP 地址和端口也要与 `request.json` 的 `host` 对应。
- 启动两端后，用本地转发端口验证请求和回包。若报证书名称不匹配，核对 `host` 与 tunnel-server 证书的 SAN；若密钥库无法打开，核对工作目录、文件路径和对应的密码变量。

### 用 PowerShell 脚本启动 tunnel-server（Windows）

把 [server.start.ps1](cmd/powershell/server.start.ps1)、`tunnel-server.jar` 和 `fw_config` 放在同一目录，在 PowerShell 中执行 `.\server.start.ps1`。脚本使用下面示例中的两个 Demo 密码，适用于用相同密码生成的测试证书。

容器部署见 [用 Docker Compose 启动 tunnel-server](tunnel-server-docker-compose.md)。

### 用 PowerShell 脚本启动 tunnel-client（Windows）

把所需脚本、`tunnel-client-1.0.2-JDK21.jar` 和 `fw_config` 放在同一目录。两个脚本都使用下面示例中的 tunnel-client Demo 密码。

- 日志模式：将 `request.json` 的 `outputMode` 设置为 `logs`，执行 [`.\client.start-log.ps1`](cmd/powershell/client.start-log.ps1)。
- 监控面板：将 `request.json` 的 `outputMode` 设置为 `dashboard`，执行 [`.\client.start-display.ps1`](cmd/powershell/client.start-display.ps1)。

### 用 `java -jar` 启动（PowerShell）

在**包含 `fw_config` 的目录**打开 PowerShell，把环境变量和 `java -jar` 放在同一条命令中。下面使用 Demo 密码，把 JAR 路径和密码换成实际值。

启动 tunnel-server：

```powershell
$env:FW_RESPONSE_KEYSTORE_PASSWORD='Nfi*&ad457FGqi'; $env:FW_RESPONSE_TRUSTSTORE_PASSWORD='Rifj$h*3fUzmY90'; java -jar .\tunnel-server.jar
FW_RESPONSE_KEYSTORE_PASSWORD=Nfi*&ad457FGqi; FW_RESPONSE_TRUSTSTORE_PASSWORD=Rifj$h*3fUzmY90
```

另开一个 PowerShell，在包含 tunnel-client 配置的工作目录启动 tunnel-client：

```powershell
$env:FW_REQUEST_KEYSTORE_PASSWORD='H#HFI127%#jdg'; $env:FW_REQUEST_TRUSTSTORE_PASSWORD='hfIW&46vdREfLO'; java -jar .\tunnel-client.jar
FW_REQUEST_KEYSTORE_PASSWORD=H#HFI127%#jdg; FW_REQUEST_TRUSTSTORE_PASSWORD=hfIW&46vdREfLO
```

每条命令的两个密码必须分别与该端的 `keyStore`、`trustStore` 文件匹配。Java 会继承当前 PowerShell 设置的环境变量，无需传 `-D`；配置文件的 `keyStorePasswordEnv` 和 `trustStorePasswordEnv` 仍然只填变量名。配置和证书的相对路径按**当前工作目录**解析，不按 JAR 所在目录解析。

完整配置字段见 [port-forwarder 配置](configuration.md#tunnel-server-双向-tls)。
