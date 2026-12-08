@echo off
rem Adds "HEVC-CPU-slower-but-HQ" and "HEVC-GPU-faster-but-LQ" to Explorer right-click > Send to
set "SENDTO=%APPDATA%\Microsoft\Windows\SendTo"
powershell -NoProfile -Command "$s=New-Object -ComObject WScript.Shell; foreach($n in 'HEVC-CPU-slower-but-HQ','HEVC-GPU-faster-but-LQ'){ $l=$s.CreateShortcut(\"$env:SENDTO\$n.lnk\"); $l.TargetPath='%~dp0'+$n+'.bat'; $l.WorkingDirectory='%~dp0'; $l.Save() }"
echo Installed to %SENDTO%
pause
