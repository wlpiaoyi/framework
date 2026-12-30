$ErrorActionPreference = 'Stop'

$Jar = Join-Path $PSScriptRoot 'proxy-server-1.0.2-JDK21.jar'
$KeyStorePassword = 'LpSrv#2026Dev'
$AdminPassword = 'LpAdm#2026Dev'

$previousKeyStorePassword = $env:LANPROXY_SERVER_KEYSTORE_PASSWORD
$previousAdminPassword = $env:LANPROXY_ADMIN_PASSWORD

if (-not (Test-Path -LiteralPath $Jar)) {
    throw "找不到 JAR: $Jar"
}

Push-Location -LiteralPath $PSScriptRoot
try {
    $env:LANPROXY_SERVER_KEYSTORE_PASSWORD = $KeyStorePassword
    $env:LANPROXY_ADMIN_PASSWORD = $AdminPassword
    & java '-Dfile.encoding=UTF-8' -jar $Jar
    $result = $LASTEXITCODE
} finally {
    $env:LANPROXY_SERVER_KEYSTORE_PASSWORD = $previousKeyStorePassword
    $env:LANPROXY_ADMIN_PASSWORD = $previousAdminPassword
    Pop-Location
}

exit $result
