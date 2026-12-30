@echo off
setlocal EnableExtensions EnableDelayedExpansion
rem Demo only. These passwords match hub-mtls-credentials.md and must not be used in production.
rem Usage: tls.generate.bat <hub-host>
rem hub-host is the host part of request.json "host", without the port.

set "HubHost=aig.portfoword.com"
REM set "HubHost=192.168.100.107"
set "ValidityDays=3650"
rem %% is escaped so the stored value contains a single %.
set "FW_REQUEST_KEYSTORE_PASSWORD=J@HFI127#jdg"
set "FW_REQUEST_TRUSTSTORE_PASSWORD=hfIW&46vdREfLO"
set "FW_RESPONSE_KEYSTORE_PASSWORD=Nfi*&ad457FGqi"
set "FW_RESPONSE_TRUSTSTORE_PASSWORD=Rifj$h*3fUzmY90"

if "%HubHost%"=="" (
  echo Usage: tls.generate.bat ^<hub-host^>
  echo Example: tls.generate.bat 
  echo Example: tls.generate.bat 
  goto :exit1
)
echo %HubHost%| findstr /r /c:"^[A-Za-z0-9.-][A-Za-z0-9.-]*$" >nul
if errorlevel 1 (
  echo hub-host must be a host name or IPv4 address, without a port.
  goto :exit1
)
echo %HubHost%| findstr /r /c:"^[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*$" >nul
if errorlevel 1 (
  set "HubSan=dns:%HubHost%"
) else (
  set "HubSan=ip:%HubHost%"
)
echo %ValidityDays%| findstr /r /c:"^[1-9][0-9]*$" >nul
if errorlevel 1 (
  echo ValidityDays must be a positive integer.
  goto :exit1
)

where keytool >nul 2>&1
if errorlevel 1 (
  echo keytool not found. Put the JDK 21 bin directory on PATH.
  goto :exit1
)

set "TlsDir=tls"
if exist "%TlsDir%\response.p12" goto :exists
if exist "%TlsDir%\request.p12" goto :exists
if exist "%TlsDir%\request-trust.p12" goto :exists
if exist "%TlsDir%\response-trust.p12" goto :exists
if exist "%TlsDir%\response.crt" goto :exists
if exist "%TlsDir%\request.crt" goto :exists

echo.
set "RandomAnswer="
set /p "RandomAnswer=Use random passwords (15-20 chars, 0-9 A-Z a-z)? [Y/N] "
if /i "%RandomAnswer%"=="Y" goto :randomPasswords
if /i "%RandomAnswer%"=="YES" goto :randomPasswords
goto :passwordsReady

:randomPasswords
set "PwCount=0"
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "$chars='0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'.ToCharArray(); $rng=[System.Security.Cryptography.RandomNumberGenerator]::Create(); 1..4 | ForEach-Object { $lenByte=New-Object byte[] 1; do { $rng.GetBytes($lenByte) } while ($lenByte[0] -ge 252); $len=15+($lenByte[0] %% 6); $out=New-Object char[] $len; $b=New-Object byte[] 1; for ($i=0; $i -lt $len; $i++) { do { $rng.GetBytes($b) } while ($b[0] -ge 248); $out[$i]=$chars[$b[0] %% 62] }; -join $out }; $rng.Dispose()"`) do (
  set /a PwCount+=1
  if !PwCount! equ 1 set "FW_REQUEST_KEYSTORE_PASSWORD=%%P"
  if !PwCount! equ 2 set "FW_REQUEST_TRUSTSTORE_PASSWORD=%%P"
  if !PwCount! equ 3 set "FW_RESPONSE_KEYSTORE_PASSWORD=%%P"
  if !PwCount! equ 4 set "FW_RESPONSE_TRUSTSTORE_PASSWORD=%%P"
)
if not "!PwCount!"=="4" (
  echo Failed to generate random passwords.
  goto :exit1
)
call :assertPassword "!FW_REQUEST_KEYSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
call :assertPassword "!FW_REQUEST_TRUSTSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
call :assertPassword "!FW_RESPONSE_KEYSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
call :assertPassword "!FW_RESPONSE_TRUSTSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
goto :passwordsReady

:badRandomPassword
echo Failed to generate random passwords.
goto :exit1

:passwordsReady
if not exist "%TlsDir%" mkdir "%TlsDir%"
if errorlevel 1 goto :exit1


keytool -genkeypair -alias hub -keyalg EC -groupname secp256r1 -validity %ValidityDays% -dname "CN=%HubHost%" -ext "SAN=%HubSan%" -ext "EKU=serverAuth" -storetype PKCS12 -keystore "%TlsDir%\response.p12" -storepass:env FW_RESPONSE_KEYSTORE_PASSWORD
if errorlevel 1 goto :fail

keytool -genkeypair -alias request -keyalg EC -groupname secp256r1 -validity %ValidityDays% -dname "CN=port-forwarder-request" -ext "EKU=clientAuth" -storetype PKCS12 -keystore "%TlsDir%\request.p12" -storepass:env FW_REQUEST_KEYSTORE_PASSWORD
if errorlevel 1 goto :fail

keytool -exportcert -rfc -alias hub -keystore "%TlsDir%\response.p12" -storepass:env FW_RESPONSE_KEYSTORE_PASSWORD -file "%TlsDir%\response.crt"
if errorlevel 1 goto :fail

keytool -exportcert -rfc -alias request -keystore "%TlsDir%\request.p12" -storepass:env FW_REQUEST_KEYSTORE_PASSWORD -file "%TlsDir%\request.crt"
if errorlevel 1 goto :fail

keytool -importcert -noprompt -alias hub -file "%TlsDir%\response.crt" -storetype PKCS12 -keystore "%TlsDir%\request-trust.p12" -storepass:env FW_REQUEST_TRUSTSTORE_PASSWORD
if errorlevel 1 goto :fail

keytool -importcert -noprompt -alias request -file "%TlsDir%\request.crt" -storetype PKCS12 -keystore "%TlsDir%\response-trust.p12" -storepass:env FW_RESPONSE_TRUSTSTORE_PASSWORD
if errorlevel 1 goto :fail

echo Created demo TLS files in %CD%\%TlsDir%
echo tunnel-server host: %HubHost%
echo tunnel-server SAN:  %HubSan%
echo Validity: %ValidityDays% days
echo tunnel-server: response.p12 response-trust.p12
echo tunnel-client:  request.p12 request-trust.p12
echo Public certificates: response.crt request.crt
echo.
set "COPY_RESPONSE_START=$env:FW_RESPONSE_KEYSTORE_PASSWORD='!FW_RESPONSE_KEYSTORE_PASSWORD!'; $env:FW_RESPONSE_TRUSTSTORE_PASSWORD='!FW_RESPONSE_TRUSTSTORE_PASSWORD!'; java -jar .\tunnel-server.jar"
set "COPY_REQUEST_START=$env:FW_REQUEST_KEYSTORE_PASSWORD='!FW_REQUEST_KEYSTORE_PASSWORD!'; $env:FW_REQUEST_TRUSTSTORE_PASSWORD='!FW_REQUEST_TRUSTSTORE_PASSWORD!'; java -jar .\tunnel-client.jar"
set "COPY_REQUEST_ENV=FW_REQUEST_KEYSTORE_PASSWORD=!FW_REQUEST_KEYSTORE_PASSWORD!; FW_REQUEST_TRUSTSTORE_PASSWORD=!FW_REQUEST_TRUSTSTORE_PASSWORD!"
set "COPY_RESPONSE_ENV=FW_RESPONSE_KEYSTORE_PASSWORD=!FW_RESPONSE_KEYSTORE_PASSWORD!; FW_RESPONSE_TRUSTSTORE_PASSWORD=!FW_RESPONSE_TRUSTSTORE_PASSWORD!"
powershell -NoProfile -Command "Write-Host ''; Write-Host '==================== copy ====================' -ForegroundColor Cyan; Write-Host $env:COPY_RESPONSE_START -ForegroundColor Yellow; Write-Host $env:COPY_REQUEST_START -ForegroundColor Yellow; Write-Host $env:COPY_REQUEST_ENV -ForegroundColor Yellow; Write-Host $env:COPY_RESPONSE_ENV -ForegroundColor Yellow; Write-Host '==============================================' -ForegroundColor Cyan; Write-Host ''"
if errorlevel 1 (
  echo !COPY_RESPONSE_START!
  echo !COPY_REQUEST_START!
  echo !COPY_REQUEST_ENV!
  echo !COPY_RESPONSE_ENV!
)

set "DestDir="
if exist "fw_config\forwarding\" set "DestDir=%CD%\fw_config\forwarding\tls"
if not defined DestDir (
  for %%I in ("%~dp0..\..\..") do (
    if exist "%%~fI\fw_config\forwarding\" set "DestDir=%%~fI\fw_config\forwarding\tls"
  )
)
if not defined DestDir (
  echo Cannot find fw_config\forwarding. Generated files remain in %TlsDir%.
  goto :exit0
)

set "MoveAnswer="
set /p "MoveAnswer=Move generated files to %DestDir%? [Y/N] "
if /i not "%MoveAnswer%"=="Y" if /i not "%MoveAnswer%"=="YES" (
  echo Left generated files in %CD%\%TlsDir%
  goto :exit0
)

if not exist "%DestDir%" mkdir "%DestDir%"
if errorlevel 1 (
  echo Cannot create %DestDir%. Generated files remain in %TlsDir%.
  goto :exit1
)

for %%F in (response.p12 request.p12 request-trust.p12 response-trust.p12 response.crt request.crt) do (
  move /y "%TlsDir%\%%F" "%DestDir%\%%F" >nul
  if errorlevel 1 (
    echo Failed to move %%F to %DestDir%.
    goto :exit1
  )
)
if exist "%TlsDir%\" rmdir "%TlsDir%" 2>nul
echo Moved TLS files to %DestDir%
goto :exit0

:exists
echo %TlsDir% already contains TLS files. Move or delete them before generating again.
goto :exit1

:fail
echo keytool failed. Incomplete files may remain in %TlsDir%.
goto :exit1

:exit0
rem ping waits even when stdin is redirected; timeout does not.
ping -n 11 127.0.0.1 >nul
exit /b 0

:exit1
ping -n 11 127.0.0.1 >nul
exit /b 1

:assertPassword
set "CheckPw=%~1"
if "%CheckPw%"=="" exit /b 1
echo %CheckPw%| findstr /r /c:"^[A-Za-z0-9][A-Za-z0-9]*$" >nul
if errorlevel 1 exit /b 1
set "CheckLen=0"
:assertPasswordLen
if defined CheckPw (
  set "CheckPw=%CheckPw:~1%"
  set /a CheckLen+=1
  goto :assertPasswordLen
)
if %CheckLen% lss 15 exit /b 1
if %CheckLen% gtr 20 exit /b 1
exit /b 0
