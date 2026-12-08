@echo off
rem pixel-hevc: CPU (libx265 slow, CRF 16) - best quality, smallest files.
rem Drag files/folders onto this file, or use it from right-click > Send to.
chcp 65001 >nul
where py >nul 2>nul && (py -3 "%~dp0..\pixel_hevc.py" %*) || (python "%~dp0..\pixel_hevc.py" %*)
echo.
pause
