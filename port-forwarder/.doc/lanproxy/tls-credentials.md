# lanproxy TLS 凭据

阶段 2 起，`proxy-client` 与 `proxy-server` 之间只走 TLS 1.3。服务器出示证书，客户端用信任库校验服务器证书和 SAN。首期不做客户端证书认证，身份以管理台发放的 token 为准。

证书目录 `fw_config/lanproxy/tls/` 已加入 Git 忽略。不要把 `.p12` 和密码提交进仓库。

以下命令使用 PowerShell，并在仓库根目录执行。本机 `keytool` 使用 JDK 21：

```text
C:\Program Files\jdk-21.0.12.1\bin\keytool.exe
```

## 1. 本机联调密码

JSON 里只保存环境变量名：

- 服务器：`LANPROXY_SERVER_KEYSTORE_PASSWORD`
- 客户端：`LANPROXY_CLIENT_TRUSTSTORE_PASSWORD`
- 管理台：`LANPROXY_ADMIN_PASSWORD`

本地演示可用下面这组密码。它们只用于本机开发，不要用于实际部署。

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
```

`$env:` 只对当前 PowerShell 及其子进程生效。IDE 启动时需要把同样的变量填进运行配置。

## 2. 生成服务器证书和客户端信任库

`client.json` 里当前 `serverHost` 是 `127.0.0.1`，因此服务器证书 SAN 使用 `ip:127.0.0.1`。若改成域名，把 SAN 换成对应的 `dns:` 名称。

```powershell
$Keytool = 'C:\Program Files\jdk-21.0.12.1\bin\keytool.exe'
$TlsDir = 'fw_config/lanproxy/tls'
New-Item -ItemType Directory -Force $TlsDir | Out-Null

& $Keytool -genkeypair -alias lanproxy-server -keyalg EC -groupname secp256r1 -validity 3650 `
  -dname 'CN=lanproxy-server' -ext 'SAN=ip:127.0.0.1' -ext 'EKU=serverAuth' `
  -storetype PKCS12 -keystore "$TlsDir/server.p12" `
  -storepass:env LANPROXY_SERVER_KEYSTORE_PASSWORD

& $Keytool -exportcert -rfc -alias lanproxy-server -keystore "$TlsDir/server.p12" `
  -storepass:env LANPROXY_SERVER_KEYSTORE_PASSWORD -file "$TlsDir/server.crt"

& $Keytool -importcert -noprompt -alias lanproxy-server -file "$TlsDir/server.crt" `
  -storetype PKCS12 -keystore "$TlsDir/client-trust.p12" `
  -storepass:env LANPROXY_CLIENT_TRUSTSTORE_PASSWORD
```

生成后应有：

```text
fw_config/lanproxy/tls/server.p12
fw_config/lanproxy/tls/client-trust.p12
```

`server.crt` 只用于导入信任库，导入后可以删掉。

Windows 上也可以用 [`cmd/tls.generate.bat`](cmd/tls.generate.bat) 生成同一组文件。默认 `server-host` 是 `127.0.0.1`。若客户端改连域名，把该域名作为参数传入，证书 SAN 会写成对应的 `dns:` 名称。脚本会询问是否使用随机密码，以及是否把生成结果移到 `fw_config/lanproxy/tls/`。目标目录已有同名文件时不会覆盖。

## 3. 启动

在仓库根目录、已设置对应环境变量的终端中：

阶段 6 起，启动服务器前还要设置 `LANPROXY_ADMIN_PASSWORD`。管理台用户名是 `admin`。

```powershell
$env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
$env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-server/target/proxy-server-1.0.2-JDK21.jar
```

另开一个终端，同样先设置客户端信任库密码，再启动：

```powershell
$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
& 'C:\Program Files\jdk-21.0.12.1\bin\java.exe' -jar port-forwarder/proxy-client/target/proxy-client-1.0.2-JDK21.jar
```

### 用 PowerShell 脚本启动（Windows）

在仓库根目录执行下面两个脚本。它们会设置上面的 Demo 密码，并使用已打包的 JAR。部署时把脚本、对应 JAR 和 `fw_config` 放在同一目录，再执行脚本。

```powershell
.\port-forwarder\.doc\lanproxy\cmd\powershell\server.start.ps1
.\port-forwarder\.doc\lanproxy\cmd\powershell\client.start.ps1
```

同一台机器跑第二个客户端时，把另一份配置路径传给客户端脚本：

```powershell
.\port-forwarder\.doc\lanproxy\cmd\powershell\client.start.ps1 fw_config\lanproxy\client-home-pc.json
```

容器只部署 `proxy-server` 时，见 [用 Docker Compose 启动 proxy-server](proxy-server-docker-compose.md)。

缺少证书、缺少密码环境变量、SAN 与 `serverHost` 不一致时，进程应给出可读错误并停止接入。

## 4. 阶段 2 预置客户端

阶段 2 还没有管理台，token 预先写在配置文件里，日志不会打印它。

客户端登录用的 token 明文在 `fw_config/lanproxy/client.json`：

```json
{
  "clientId": "office-a",
  "token": "dev-office-a-token"
}
```

服务器校验用的摘要在 `fw_config/lanproxy/clients/office-a.json` 的 `tokenHash`。这个文件不保存明文。

验证错误 token 时，只改 `client.json` 的 `token`。看完后改回 `dev-office-a-token`。这是阶段 2 的预置值，便于在还没有管理台时验证认证。管理台完成后，改为使用当次发放的 token。
