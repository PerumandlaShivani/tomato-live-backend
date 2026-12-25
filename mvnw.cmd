@echo off
setlocal enabledelayedexpansion

set "SCRIPT_DIR=%~dp0"
set "PROPS=%SCRIPT_DIR%.mvn\wrapper\maven-wrapper.properties"

if not exist "%PROPS%" (
    echo Error: %PROPS% not found. 1>&2
    exit /b 1
)

for /f "usebackq tokens=1,* delims==" %%A in ("%PROPS%") do (
    if "%%A"=="distributionUrl" set "DISTRIBUTION_URL=%%B"
)

for %%F in ("%DISTRIBUTION_URL%") do set "ARCHIVE_NAME=%%~nxF"
set "MAVEN_DIR_NAME=%ARCHIVE_NAME:-bin.zip=%"

if not defined MAVEN_USER_HOME set "MAVEN_USER_HOME=%USERPROFILE%\.m2"
set "DIST_DIR=%MAVEN_USER_HOME%\wrapper\dists\%MAVEN_DIR_NAME%"
set "MVN_CMD=%DIST_DIR%\%MAVEN_DIR_NAME%\bin\mvn.cmd"

if not exist "%MVN_CMD%" (
    if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
    set "TMP_ZIP=%DIST_DIR%\%ARCHIVE_NAME%"
    echo Downloading %DISTRIBUTION_URL%...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12; Invoke-WebRequest -Uri '%DISTRIBUTION_URL%' -OutFile '%TMP_ZIP%'; Expand-Archive -Path '%TMP_ZIP%' -DestinationPath '%DIST_DIR%' -Force; Remove-Item '%TMP_ZIP%' -Force"
    if errorlevel 1 (
        echo Error: Failed to download or extract Maven. 1>&2
        exit /b 1
    )
)

call "%MVN_CMD%" %*
exit /b %ERRORLEVEL%
