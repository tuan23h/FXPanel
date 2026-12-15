@echo off
setlocal EnableDelayedExpansion
title FX MT5 Bridge Server (GUI)
cd /d "%~dp0"

if exist "%~dp0dist\FX_VPS_Server.exe" (
    start "" "%~dp0dist\FX_VPS_Server.exe" --autostart
    exit /b 0
)

set "PYTHON_EXE=C:\Users\Admin\.local\bin\python3.11.exe"
if not exist "%PYTHON_EXE%" (
    where python >nul 2>nul
    if %errorlevel%==0 (
        set "PYTHON_EXE=python"
    ) else (
        echo [!] Khong tim thay Python. Vui long cai Python 3.10+ hoac chay FX_VPS_Server.exe.
        pause
        exit /b 1
    )
)

"%PYTHON_EXE%" "%~dp0vps_gui.py" --autostart
