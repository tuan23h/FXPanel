@echo off
title Cai dat Tu Khoi Dong VPS Server
cd /d "%~dp0"

set "TASK_NAME=ForexAssistant_VPS_Server"
set "WATCHDOG_PATH=%~dp0watchdog_bridge.bat"

echo Dang dang ky Task Scheduler tu dong chay khi VPS khoi dong...
schtasks /Create /TN "%TASK_NAME%" /TR "\"%WATCHDOG_PATH%\"" /SC ONLOGON /RL HIGHEST /F

if %errorlevel%==0 (
    echo [+] Da cai dat tu khoi dong thanh cong: %TASK_NAME%
    echo [+] Moi khi VPS khoi dong lai sau khi tat dot ngot, server se tu dong chay lai.
    echo [*] Dang khoi chay ngay lap tuc...
    schtasks /Run /TN "%TASK_NAME%"
) else (
    echo [-] Loi: Vui long chay file nay voi quyen Administrator ^(Run as Administrator^).
)
pause
