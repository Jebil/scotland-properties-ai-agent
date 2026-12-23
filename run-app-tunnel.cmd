@echo off
setlocal
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-app.ps1" -PublicTunnel %*
set "EXIT_CODE=%ERRORLEVEL%"
if %EXIT_CODE% NEQ 0 (
    echo.
    echo Launcher finished with exit code %EXIT_CODE%.
    pause
    exit /b %EXIT_CODE%
)
