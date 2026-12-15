@echo off
title Go bo Tu Khoi Dong VPS Server
set "TASK_NAME=ForexAssistant_VPS_Server"

schtasks /Delete /TN "%TASK_NAME%" /F
if %errorlevel%==0 (
    echo [+] Da go bo task %TASK_NAME%.
) else (
    echo [-] Khong tim thay task hoac thieu quyen Administrator.
)
pause
