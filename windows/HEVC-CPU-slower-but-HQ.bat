@echo off
rem pixel-hevc: CPU (libx265 slow, CRF 16) - best quality, smallest files.
rem Drag AV1 videos or folders onto this file, or use right-click > Send to.
chcp 65001 >nul
where py >nul 2>nul || goto usepython
py -3 "%~dp0..\pixel_hevc.py" --pause %*
goto :eof
:usepython
python "%~dp0..\pixel_hevc.py" --pause %*
