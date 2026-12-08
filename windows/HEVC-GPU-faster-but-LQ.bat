@echo off
rem pixel-hevc: GPU (AMD AMF / NVIDIA NVENC / Intel QSV) - ~20x faster, ~40% larger files.
rem Drag files/folders onto this file, or use it from right-click > Send to.
chcp 65001 >nul
where py >nul 2>nul && (py -3 "%~dp0..\pixel_hevc.py" --fast %*) || (python "%~dp0..\pixel_hevc.py" --fast %*)
echo.
pause
