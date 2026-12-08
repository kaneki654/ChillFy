@echo off
cd /d "%~dp0"
if not exist node_modules (
  echo Installing dependencies...
  call npm install || (echo npm install failed & pause & exit /b 1)
)
for /f "tokens=5" %%p in ('netstat -ano ^| findstr ":9798" ^| findstr LISTENING') do taskkill /f /pid %%p >nul 2>&1
start "ChillFy Downloads" cmd /k node downloader\server.js
call run_disk.bat
