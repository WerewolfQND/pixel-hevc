@echo off
del "%APPDATA%\Microsoft\Windows\SendTo\HEVC-CPU-slower-but-HQ.lnk" 2>nul
del "%APPDATA%\Microsoft\Windows\SendTo\HEVC-GPU-faster-but-LQ.lnk" 2>nul
echo Removed.
pause
