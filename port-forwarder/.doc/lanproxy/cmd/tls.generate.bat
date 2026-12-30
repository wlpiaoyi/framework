@echo off
setlocal EnableExtensions EnableDelayedExpansion
rem Demo only. These passwords match tls-credentials.md and must not be used in production.
rem Usage: tls.generate.bat [server-host]
rem server-host is client.json "serverHost", without the port. Default is 127.0.0.1.

set "ServerHost=127.0.0.1"
if not "%~1"=="" set "ServerHost=%~1"
set "ValidityDays=3650"
set "LANPROXY_SERVER_KEYSTORE_PASSWORD=LpSrv#2026Dev"
set "LANPROXY_CLIENT_TRUSTSTORE_PASSWORD=LpCli#2026Dev"

if "%ServerHost%"=="" (
  echo Usage: tls.generate.bat [server-host]
  echo Example: tls.generate.bat 127.0.0.1
  goto :exit1
)
echo %ServerHost%| findstr /r /c:"^[A-Za-z0-9.-][A-Za-z0-9.-]*$" >nul
if errorlevel 1 (
  echo server-host must be a host name or IPv4 address, without a port.
  goto :exit1
)
echo %ServerHost%| findstr /r /c:"^[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*$" >nul
if errorlevel 1 (
  set "ServerSan=dns:%ServerHost%"
) else (
  set "ServerSan=ip:%ServerHost%"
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
if exist "%TlsDir%\server.p12" goto :exists
if exist "%TlsDir%\client-trust.p12" goto :exists
if exist "%TlsDir%\server.crt" goto :exists

echo.
set "RandomAnswer="
set /p "RandomAnswer=Use random passwords (15-20 chars, 0-9 A-Z a-z)? [Y/N] "
if /i "%RandomAnswer%"=="Y" goto :randomPasswords
if /i "%RandomAnswer%"=="YES" goto :randomPasswords
goto :passwordsReady

:randomPasswords
set "PwCount=0"
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "$chars='0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'.ToCharArray(); $rng=[System.Security.Cryptography.RandomNumberGenerator]::Create(); 1..2 | ForEach-Object { $lenByte=New-Object byte[] 1; do { $rng.GetBytes($lenByte) } while ($lenByte[0] -ge 252); $len=15+($lenByte[0] %% 6); $out=New-Object char[] $len; $b=New-Object byte[] 1; for ($i=0; $i -lt $len; $i++) { do { $rng.GetBytes($b) } while ($b[0] -ge 248); $out[$i]=$chars[$b[0] %% 62] }; -join $out }; $rng.Dispose()"`) do (
  set /a PwCount+=1
  if !PwCount! equ 1 set "LANPROXY_SERVER_KEYSTORE_PASSWORD=%%P"
  if !PwCount! equ 2 set "LANPROXY_CLIENT_TRUSTSTORE_PASSWORD=%%P"
)
if not "!PwCount!"=="2" (
  echo Failed to generate random passwords.
  goto :exit1
)
call :assertPassword "!LANPROXY_SERVER_KEYSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
call :assertPassword "!LANPROXY_CLIENT_TRUSTSTORE_PASSWORD!"
if errorlevel 1 goto :badRandomPassword
goto :passwordsReady

:badRandomPassword
echo Failed to generate random passwords.
goto :exit1

:passwordsReady
if not exist "%TlsDir%" mkdir "%TlsDir%"
if errorlevel 1 goto :exit1

keytool -genkeypair -alias lanproxy-server -keyalg EC -groupname secp256r1 -validity %ValidityDays% -dname "CN=%ServerHost%" -ext "SAN=%ServerSan%" -ext "EKU=serverAuth" -storetype PKCS12 -keystore "%TlsDir%\server.p12" -storepass:env LANPROXY_SERVER_KEYSTORE_PASSWORD
if errorlevel 1 goto :fail

keytool -exportcert -rfc -alias lanproxy-server -keystore "%TlsDir%\server.p12" -storepass:env LANPROXY_SERVER_KEYSTORE_PASSWORD -file "%TlsDir%\server.crt"
if errorlevel 1 goto :fail

keytool -importcert -noprompt -alias lanproxy-server -file "%TlsDir%\server.crt" -storetype PKCS12 -keystore "%TlsDir%\client-trust.p12" -storepass:env LANPROXY_CLIENT_TRUSTSTORE_PASSWORD
if errorlevel 1 goto :fail

echo Created demo TLS files in %CD%\%TlsDir%
echo proxy-server host: %ServerHost%
echo proxy-server SAN:  %ServerSan%
echo Validity: %ValidityDays% days
echo proxy-server: server.p12
echo proxy-client: client-trust.p12
echo Public certificate: server.crt
echo.
set "COPY_SERVER_START=$env:LANPROXY_SERVER_KEYSTORE_PASSWORD='!LANPROXY_SERVER_KEYSTORE_PASSWORD!'; $env:LANPROXY_ADMIN_PASSWORD='LpAdm#2026Dev'; java -jar .\proxy-server.jar"
set "COPY_CLIENT_START=$env:LANPROXY_CLIENT_TRUSTSTORE_PASSWORD='!LANPROXY_CLIENT_TRUSTSTORE_PASSWORD!'; java -jar .\proxy-client.jar"
set "COPY_SERVER_ENV=LANPROXY_SERVER_KEYSTORE_PASSWORD=!LANPROXY_SERVER_KEYSTORE_PASSWORD!; LANPROXY_ADMIN_PASSWORD=LpAdm#2026Dev"
set "COPY_CLIENT_ENV=LANPROXY_CLIENT_TRUSTSTORE_PASSWORD=!LANPROXY_CLIENT_TRUSTSTORE_PASSWORD!"
powershell -NoProfile -Command "Write-Host ''; Write-Host '==================== copy ====================' -ForegroundColor Cyan; Write-Host $env:COPY_SERVER_START -ForegroundColor Yellow; Write-Host $env:COPY_CLIENT_START -ForegroundColor Yellow; Write-Host $env:COPY_CLIENT_ENV -ForegroundColor Yellow; Write-Host $env:COPY_SERVER_ENV -ForegroundColor Yellow; Write-Host '==============================================' -ForegroundColor Cyan; Write-Host ''"
if errorlevel 1 (
  echo !COPY_SERVER_START!
  echo !COPY_CLIENT_START!
  echo !COPY_CLIENT_ENV!
  echo !COPY_SERVER_ENV!
)

set "DestDir="
if exist "fw_config\lanproxy\" set "DestDir=%CD%\fw_config\lanproxy\tls"
if not defined DestDir (
  for %%I in ("%~dp0..\..\..\..") do (
    if exist "%%~fI\fw_config\lanproxy\" set "DestDir=%%~fI\fw_config\lanproxy\tls"
  )
)
if not defined DestDir (
  echo Cannot find fw_config\lanproxy. Generated files remain in %TlsDir%.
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

for %%F in (server.p12 client-trust.p12 server.crt) do (
  if exist "%DestDir%\%%F" (
    echo %DestDir% already contains %%F. Move or delete it before generating again.
    echo Generated files remain in %CD%\%TlsDir%.
    goto :exit1
  )
)

for %%F in (server.p12 client-trust.p12 server.crt) do (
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
