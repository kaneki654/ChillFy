@echo off
rem Builds dist\ChillFy.exe and manifest.json (see launcher\build.py). Options pass through:
rem   build.bat --notes "New themes"      build.bat --keep-version      build.bat --version 1.2.0
cd /d "%~dp0"
rem the real Python (the "python" on PATH can be the Microsoft Store stub)
set "PY=python"
if exist "%LOCALAPPDATA%\Python\bin\python.exe" set "PY=%LOCALAPPDATA%\Python\bin\python.exe"
"%PY%" launcher\build.py %*
set "RC=%ERRORLEVEL%"
rem double-clicked: keep the window open to show the result
echo %cmdcmdline% | find /i "%~f0" >nul && pause
exit /b %RC%
