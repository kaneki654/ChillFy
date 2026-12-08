@echo off
cd /d "C:\Users\ASUS VIVOBOOK\folder\Chillfy"
taskkill /f /t /im Spotify.exe >nul 2>&1
:waitspot
tasklist /fi "imagename eq Spotify.exe" | find /i "Spotify.exe" >nul && (timeout /t 1 /nobreak >nul & taskkill /f /t /im Spotify.exe >nul 2>&1 & goto waitspot)
timeout /t 1 /nobreak >nul
del run_done.txt >nul 2>&1
rem the real Python (the "python" on PATH can be the Microsoft Store stub, which patches nothing)
set "PY=python"
if exist "%LOCALAPPDATA%\Python\bin\python.exe" set "PY=%LOCALAPPDATA%\Python\bin\python.exe"
"%PY%" diskpatch.py > disk_out.txt 2>&1
start "" "%APPDATA%\Spotify\Spotify.exe"
timeout /t 18 /nobreak >nul
echo ---- spotify process after 18s ---->> disk_out.txt
tasklist /fi "imagename eq Spotify.exe" >> disk_out.txt 2>&1
echo DONE> run_done.txt
