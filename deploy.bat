@echo off
setlocal EnableExtensions

set "SERVER=root@192.168.178.26"
set "REMOTE_DIR=/opt/tacticus-bot"
set "JAR_PATH=target\notebooklm-exporter-1.0-SNAPSHOT-bot.jar"
set "ARCHIVE=data_bundle.tar.gz"

if not exist "bot.properties" (
    echo [ERROR] bot.properties not found in project root.
    exit /b 1
)
if not exist "setup_server.sh" (
    echo [ERROR] setup_server.sh not found in project root.
    exit /b 1
)
if not exist "data" (
    echo [ERROR] data directory not found.
    exit /b 1
)

echo [1/4] Building bot JAR with Maven...
call mvn package -DskipTests
if errorlevel 1 (
    echo [ERROR] Maven build failed.
    exit /b 1
)

if not exist "%JAR_PATH%" (
    echo [ERROR] Built JAR not found: %JAR_PATH%
    exit /b 1
)

echo [2/4] Packing static game data...
if exist "%ARCHIVE%" del /f /q "%ARCHIVE%"
tar -czf "%ARCHIVE%" --exclude=.git --exclude=my_*.json --exclude=api_key.txt --exclude=bot_emails.properties --exclude=bot_langs.properties --exclude=activity.log --exclude=*.bat -C data .
if errorlevel 1 (
    echo [ERROR] Failed to create data archive.
    exit /b 1
)

echo [3/4] Uploading files to %SERVER%...
scp "%JAR_PATH%" bot.properties setup_server.sh "%ARCHIVE%" %SERVER%:/tmp/
set "SCP_ERR=%ERRORLEVEL%"
del /f /q "%ARCHIVE%"
if not "%SCP_ERR%"=="0" (
    echo [ERROR] SCP upload failed.
    exit /b 1
)

echo [4/4] Configuring server and restarting service...
ssh %SERVER% "sed -i 's/\r$//' /tmp/setup_server.sh && bash /tmp/setup_server.sh && mv -f /tmp/notebooklm-exporter-1.0-SNAPSHOT-bot.jar %REMOTE_DIR%/ && mv -f /tmp/bot.properties %REMOTE_DIR%/ && tar -xzf /tmp/%ARCHIVE% -C %REMOTE_DIR%/data && rm -f /tmp/%ARCHIVE% /tmp/setup_server.sh && chmod 600 %REMOTE_DIR%/bot.properties && chown -R tacticusbot:tacticusbot %REMOTE_DIR% && systemctl restart tacticus-bot && systemctl status tacticus-bot --no-pager -l"
if errorlevel 1 (
    echo [ERROR] Remote deployment failed.
    exit /b 1
)

echo.
echo Deployment completed successfully.
endlocal