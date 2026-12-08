@echo off
cd /d "C:\Users\ASUS VIVOBOOK\folder\Chillfy"
taskkill /f /im Spotify.exe >nul 2>&1
del "%LOCALAPPDATA%\SpotDev\spotdev.log" >nul 2>&1
del run_done.txt >nul 2>&1
python message.py -y --no-open > build_out.txt 2>&1
start "" "%APPDATA%\Spotify\Spotify.exe"
timeout /t 25 /nobreak >nul
copy /y "%LOCALAPPDATA%\SpotDev\spotdev.log" spotdev.log >nul 2>&1
echo DONE> run_done.txt
