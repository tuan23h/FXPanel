@echo off
setlocal
title Build FX VPS Server (.exe)
cd /d "%~dp0"

set "PYTHON_EXE=%~dp0.venv\Scripts\python.exe"
if not exist "%PYTHON_EXE%" set "PYTHON_EXE=C:\Users\Admin\.local\bin\python3.11.exe"
if not exist "%PYTHON_EXE%" (
    where python >nul 2>nul
    if %errorlevel%==0 (
        set "PYTHON_EXE=python"
    ) else (
        echo [!] Khong tim thay Python.
        pause
        exit /b 1
    )
)

echo [*] Cai dat/kiem tra numpy==1.26.4, MetaTrader5, pillow, certifi, pyinstaller...
"%PYTHON_EXE%" -m pip install "numpy==1.26.4" MetaTrader5 pillow certifi pyinstaller

echo [*] Chuyen doi ..\fx.png thanh fx.ico...
"%PYTHON_EXE%" -c "from PIL import Image; img=Image.open(r'..\fx.png'); img.save('fx.ico', format='ICO', sizes=[(16,16),(32,32),(48,48),(64,64),(128,128),(256,256)])"

echo [*] Dang dong goi FX_VPS_Server.exe (Icon fx.png + Giao dien hien dai)...
"%PYTHON_EXE%" -m PyInstaller --onefile --windowed --clean --name "FX_VPS_Server" ^
    --icon "fx.ico" ^
    --add-data "fx.ico;." ^
    --collect-all "certifi" ^
    --collect-all "numpy" ^
    --collect-all "MetaTrader5" ^
    --hidden-import "mt5_bridge_server" ^
    --paths "." ^
    vps_gui.py

if %errorlevel%==0 (
    echo [+] Build thanh cong: "%~dp0dist\FX_VPS_Server.exe"
) else (
    echo [-] Build that bai.
)
pause
