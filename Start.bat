@echo off
rem Double-click this. It installs what's missing the first time, then opens the menu.
cd /d "%~dp0"
rem Keep this on one line: an update can replace this file while it runs, and Windows reads it line by line.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1" & echo. & pause & exit /b
