# 启动 proxy-server。把本脚本、proxy-server.jar 和 fw_config 放在同一目录后执行。
# 若脚本仍在仓库的 .doc/lanproxy/cmd/powershell 下，则回到仓库根目录，使用已打包的 JAR。
# Demo 密码只用于本机开发，须与 tls.generate.bat 或 tls-credentials.md 生成的证书一致。
$ErrorActionPreference = 'Stop'
$keyStorePassword = $env:LANPROXY_SERVER_KEYSTORE_PASSWORD
$adminPassword = $env:LANPROXY_ADMIN_PASSWORD

function Resolve-LanproxyServerLaunch {
    $deployJar = Join-Path $PSScriptRoot 'proxy-server.jar'
    if (Test-Path -LiteralPath $deployJar) {
        return @{ WorkDir = $PSScriptRoot; Jar = $deployJar }
    }

    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..\..')).Path
    $builtJar = Join-Path $repoRoot 'port-forwarder\proxy-server\target\proxy-server-1.0.2-JDK21.jar'
    $serverJson = Join-Path $repoRoot 'fw_config\lanproxy\server.json'
    if ((Test-Path -LiteralPath $serverJson) -and (Test-Path -LiteralPath $builtJar)) {
        return @{ WorkDir = $repoRoot; Jar = $builtJar }
    }

    throw '找不到 proxy-server.jar。把脚本、JAR 和 fw_config 放在同一目录，或先打包 proxy-server。'
}

$launch = Resolve-LanproxyServerLaunch
Push-Location -LiteralPath $launch.WorkDir
try {
    $env:LANPROXY_SERVER_KEYSTORE_PASSWORD = 'LpSrv#2026Dev'
    $env:LANPROXY_ADMIN_PASSWORD = 'LpAdm#2026Dev'
    & java -jar $launch.Jar
    $result = $LASTEXITCODE
} finally {
    $env:LANPROXY_SERVER_KEYSTORE_PASSWORD = $keyStorePassword
    $env:LANPROXY_ADMIN_PASSWORD = $adminPassword
    Pop-Location
}

exit $result
