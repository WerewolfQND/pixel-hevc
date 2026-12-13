@echo off
rem pixel-hevc: GPU (AMD AMF / NVIDIA NVENC / Intel QSV) - ~20x faster, ~40% larger files.
rem Drag AV1 videos or folders onto this file, or use right-click > Send to.
chcp 65001 >nul
where py >nul 2>nul || goto usepython
py -3 "%~dp0..\pixel_hevc.py" --fast --pause %*
goto :eof
:usepython
python "%~dp0..\pixel_hevc.py" --fast --pause %*
