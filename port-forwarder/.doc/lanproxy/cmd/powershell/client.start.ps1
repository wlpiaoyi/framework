$ErrorActionPreference = 'Stop'

$Jar = Join-Path $PSScriptRoot 'proxy-client-1.0.2-JDK21.jar'
$TrustStorePassword = 'cFpRlxV8D46nSOAfiQ'

$previousTrustStorePassword = $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD

if (-not (Test-Path -LiteralPath $Jar)) {
    throw "找不到 JAR: $Jar"
}

Push-Location -LiteralPath $PSScriptRoot
try {
    $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = $TrustStorePassword
    if ($args.Count -gt 0) {
        & java '-Dfile.encoding=UTF-8' -jar $Jar $args[0]
    } else {
        & java '-Dfile.encoding=UTF-8' -jar $Jar
    }
    $result = $LASTEXITCODE
} finally {
    $env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD = $previousTrustStorePassword
    Pop-Location
}

exit $result
