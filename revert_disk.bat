@echo off
cd /d "C:\Users\ASUS VIVOBOOK\folder\Chillfy"
taskkill /f /im Spotify.exe >nul 2>&1
set "PY=python"
if exist "%LOCALAPPDATA%\Python\bin\python.exe" set "PY=%LOCALAPPDATA%\Python\bin\python.exe"
"%PY%" diskpatch.py revert
pause
