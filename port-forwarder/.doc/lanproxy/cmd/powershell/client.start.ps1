# 启动 proxy-client。默认读取 fw_config/lanproxy/client.json。
# 同一台机器跑第二个客户端时，把另一份配置路径作为第一个参数传入。
# 把本脚本、proxy-client.jar 和 fw_config 放在同一目录后执行。
# 若脚本仍在仓库的 .doc/lanproxy/cmd/powershell 下，则回到仓库根目录，使用已打包的 JAR。
$ErrorActionPreference = 'Stop'
$trustStorePassword = $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD

function Resolve-LanproxyClientLaunch {
    $deployJar = Join-Path $PSScriptRoot 'proxy-client.jar'
    if (Test-Path -LiteralPath $deployJar) {
        return @{ WorkDir = $PSScriptRoot; Jar = $deployJar }
    }

    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..\..')).Path
    $builtJar = Join-Path $repoRoot 'port-forwarder\proxy-client\target\proxy-client-1.0.2-JDK21.jar'
    $clientJson = Join-Path $repoRoot 'fw_config\lanproxy\client.json'
    if ((Test-Path -LiteralPath $clientJson) -and (Test-Path -LiteralPath $builtJar)) {
        return @{ WorkDir = $repoRoot; Jar = $builtJar }
    }

    throw '找不到 proxy-client.jar。把脚本、JAR 和 fw_config 放在同一目录，或先打包 proxy-client。'
}

$launch = Resolve-LanproxyClientLaunch
Push-Location -LiteralPath $launch.WorkDir
try {
    $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = 'LpCli#2026Dev'
    if ($args.Count -gt 0) {
        & java '-Dfile.encoding=UTF-8' -jar $launch.Jar $args[0]
    } else {
        & java '-Dfile.encoding=UTF-8' -jar $launch.Jar
    }
    $result = $LASTEXITCODE
} finally {
    $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = $trustStorePassword
    Pop-Location
}

exit $result
