@echo off
chcp 65001 >nul
echo 正在启动【小饿外卖】双 MuMu 模拟器 + 电脑网页版四端联动演示...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-mumu-demo.ps1" -OpenWeb
echo.
pause
