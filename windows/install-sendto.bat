@echo off
rem Adds "HEVC-CPU-slower-but-HQ" and "HEVC-GPU-faster-but-LQ" to Explorer right-click > Send to.
rem The shortcuts start Python directly (not through cmd), so file names with & ^ %% ( ) are safe
rem and long selections are not cut at cmd's 8191-character limit.
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$dir='%~dp0'; $script=(Resolve-Path (Join-Path $dir '..\pixel_hevc.py')).Path;" ^
  "$py=(Get-Command py -ErrorAction SilentlyContinue).Source; $pre='-3 ';" ^
  "if(-not $py){ $py=(Get-Command python -ErrorAction SilentlyContinue).Source; $pre='' }" ^
  "if(-not $py){ Write-Host 'Python not found. Run install-dependencies.bat first.' -ForegroundColor Red; exit 1 }" ^
  "$s=New-Object -ComObject WScript.Shell; $to=[Environment]::GetFolderPath('SendTo');" ^
  "foreach($n in 'HEVC-CPU-slower-but-HQ','HEVC-GPU-faster-but-LQ'){ $l=$s.CreateShortcut((Join-Path $to ($n+'.lnk')));" ^
  "  $l.TargetPath=$py; $f=''; if($n -like '*GPU*'){ $f=' --fast' };" ^
  "  $l.Arguments=$pre+'\"'+$script+'\"'+$f+' --pause'; $l.WorkingDirectory=$dir; $l.Save() };" ^
  "Write-Host ('Installed to '+$to) -ForegroundColor Green"
pause
