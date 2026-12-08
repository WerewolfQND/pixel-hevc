@echo off
rem Installs / updates Python, FFmpeg and ExifTool with winget. Add --check to only show what would be done.
set "CHECK="
if /i "%~1"=="--check" set "CHECK=-Check"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0install-dependencies.ps1" %CHECK%
echo.
pause
