@echo off
rem Double-click this. It installs what's missing the first time, then opens the menu.
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1"
echo.
pause
