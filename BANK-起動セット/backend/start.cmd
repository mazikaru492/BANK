@echo off
setlocal
cd /d "%~dp0"
echo Starting BANK Java API. Keep this window open while using BANK.
echo If port 8080 is already in use, stop the old BANK server with Ctrl+C first.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1"
if errorlevel 1 pause
