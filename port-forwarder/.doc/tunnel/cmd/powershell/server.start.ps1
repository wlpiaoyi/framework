$ErrorActionPreference = 'Stop'
$keyStorePassword = $env:FW_RESPONSE_KEYSTORE_PASSWORD
$trustStorePassword = $env:FW_RESPONSE_TRUSTSTORE_PASSWORD

Push-Location -LiteralPath $PSScriptRoot
try {
    $env:FW_RESPONSE_KEYSTORE_PASSWORD = 'Demo-Response-Key-123'
    $env:FW_RESPONSE_TRUSTSTORE_PASSWORD = 'Demo-Response-Trust-123'
    & java -jar .\tunnel-server.jar
    $result = $LASTEXITCODE
} finally {
    $env:FW_RESPONSE_KEYSTORE_PASSWORD = $keyStorePassword
    $env:FW_RESPONSE_TRUSTSTORE_PASSWORD = $trustStorePassword
    Pop-Location
}

exit $result
