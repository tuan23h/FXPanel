@echo off
setlocal EnableDelayedExpansion
title MT5 Bridge Watchdog (Auto-Restart)
cd /d "%~dp0"

if not exist "%~dp0logs" mkdir "%~dp0logs"
set "LOG_FILE=%~dp0logs\bridge_watchdog.log"

if exist "%~dp0dist\FX_VPS_Server.exe" (
    set "TARGET_CMD=\"%~dp0dist\FX_VPS_Server.exe\" --autostart"
    goto LOOP
)

set "PYTHON_EXE=C:\Users\Admin\.local\bin\python3.11.exe"
if not exist "%PYTHON_EXE%" (
    where python >nul 2>nul
    if %errorlevel%==0 (
        set "PYTHON_EXE=python"
    ) else (
        echo [%date% %time%] [ERROR] Python not found >> "%LOG_FILE%"
        exit /b 1
    )
)
set "TARGET_CMD=\"%PYTHON_EXE%\" -u \"%~dp0mt5_bridge_server.py\""

echo [%date% %time%] [WATCHDOG] Started >> "%LOG_FILE%"

:LOOP
echo [%date% %time%] [WATCHDOG] Launching %TARGET_CMD%... >> "%LOG_FILE%"
%TARGET_CMD% >> "%LOG_FILE%" 2>&1
set "EXIT_CODE=%ERRORLEVEL%"
echo [%date% %time%] [WATCHDOG] Process exited with code %EXIT_CODE%. Restarting in 3 seconds... >> "%LOG_FILE%"
timeout /t 3 /nobreak >nul
goto LOOP
