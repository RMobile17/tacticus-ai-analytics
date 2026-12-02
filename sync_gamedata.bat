@echo off
setlocal EnableExtensions

set "REPO_URL=https://github.com/thetimmyman/tacticus-analytics.git"
set "SUBDIR=data/game-data"
set "SUBDIR_WIN=%SUBDIR:/=\%"
set "CACHE_DIR=%LOCALAPPDATA%\tacticus-gamedata-cache"
set "TARGET_DIR=%~dp0data"

where git >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Git not found in PATH.
    exit /b 1
)

if not exist "%CACHE_DIR%\.git" (
    echo [1/2] Initializing sparse clone for %SUBDIR%...
    if exist "%CACHE_DIR%" rmdir /s /q "%CACHE_DIR%"
    git clone --depth 1 --filter=blob:none --no-checkout "%REPO_URL%" "%CACHE_DIR%"
    if errorlevel 1 (
        echo [ERROR] Failed to clone repository.
        exit /b 1
    )
    git -C "%CACHE_DIR%" sparse-checkout init --cone
    if errorlevel 1 (
        echo [ERROR] Failed to initialize sparse-checkout.
        exit /b 1
    )
    git -C "%CACHE_DIR%" sparse-checkout set "%SUBDIR%"
    if errorlevel 1 (
        echo [ERROR] Failed to configure sparse-checkout path.
        exit /b 1
    )
    git -C "%CACHE_DIR%" checkout
    if errorlevel 1 (
        echo [ERROR] Failed to checkout %SUBDIR%.
        exit /b 1
    )
) else (
    echo [1/2] Fetching latest changes for %SUBDIR%...
    git -C "%CACHE_DIR%" fetch --depth 1 origin
    if errorlevel 1 (
        echo [ERROR] Failed to fetch updates.
        exit /b 1
    )
    git -C "%CACHE_DIR%" reset --hard FETCH_HEAD
    if errorlevel 1 (
        echo [ERROR] Failed to reset working tree.
        exit /b 1
    )
)

echo [2/2] Syncing files to "%TARGET_DIR%"...
if not exist "%TARGET_DIR%" (
    mkdir "%TARGET_DIR%"
    if errorlevel 1 (
        echo [ERROR] Failed to create target directory: %TARGET_DIR%
        exit /b 1
    )
)

robocopy "%CACHE_DIR%\%SUBDIR_WIN%" "%TARGET_DIR%" /E /NFL /NDL /NJH /NJS /NC /NS
if errorlevel 8 (
    echo [ERROR] Robocopy failed with exit code %ERRORLEVEL%.
    exit /b 1
)

echo.
echo Done. Updated: %TARGET_DIR%
endlocal
exit /b 0