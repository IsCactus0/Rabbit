@echo off
setlocal
cd /d "%~dp0"
where pwsh >nul 2>&1
if %errorlevel%==0 (set "PS=pwsh") else (set "PS=powershell")
if "%~1"=="" (
    echo Usage: "Deploy Rabbit.cmd" api^|monitor^|all
    echo Example: "Deploy Rabbit.cmd" monitor
    pause
    exit /b 2
)
%PS% -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy\Deploy-Rabbit.ps1" -Component "%~1"
set "RESULT=%errorlevel%"
echo.
if %RESULT%==0 (echo Deployment finished.) else (echo Deployment FAILED.)
pause
exit /b %RESULT%
