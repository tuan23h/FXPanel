@echo off
title Build FXTradePanel Windows Client (WPF)
cd /d "%~dp0FXTradePanel.Wpf"

dotnet publish -c Release -r win-x64 --self-contained false -o "%~dp0dist"
if %errorlevel%==0 (
    echo [+] Build thanh cong! File chay nam tai: "%~dp0dist\FXTradePanel.exe"
) else (
    echo [-] Build that bai.
)
pause
