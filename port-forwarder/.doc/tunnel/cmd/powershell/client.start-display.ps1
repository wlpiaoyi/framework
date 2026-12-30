$ErrorActionPreference = 'Stop'
$keyStorePassword = $env:FW_REQUEST_KEYSTORE_PASSWORD
$trustStorePassword = $env:FW_REQUEST_TRUSTSTORE_PASSWORD

Push-Location -LiteralPath $PSScriptRoot
try {
    $env:FW_REQUEST_KEYSTORE_PASSWORD = 'Demo-Request-Key-123'
    $env:FW_REQUEST_TRUSTSTORE_PASSWORD = 'Demo-Request-Trust-123'
    & java '-Dfile.encoding=UTF-8' '-Dforwarding.console.vt=true' '-Dforwarding.console.stateSymbols=emoji' -jar .\tunnel-client-1.0.2-JDK21.jar
    $result = $LASTEXITCODE
} finally {
    $env:FW_REQUEST_KEYSTORE_PASSWORD = $keyStorePassword
    $env:FW_REQUEST_TRUSTSTORE_PASSWORD = $trustStorePassword
    Pop-Location
}

exit $result
