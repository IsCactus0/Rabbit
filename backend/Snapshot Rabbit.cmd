@echo off
setlocal
cd /d "%~dp0"
where pwsh >nul 2>&1
if %errorlevel%==0 (set "PS=pwsh") else (set "PS=powershell")
rem Pass -IncludeDatabase to also copy rabbit.db.
%PS% -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy\Collect-ServerSnapshot.ps1" %*
set "RESULT=%errorlevel%"
echo.
if %RESULT%==0 (echo Snapshot finished.) else (echo Snapshot FAILED.)
pause
exit /b %RESULT%
