#!/usr/bin/env bash
# Creates two drag-and-drop apps next to this script:
#   "HEVC-CPU-slower-but-HQ.app" and "HEVC-GPU-faster-but-LQ.app".
# Drop videos or folders onto them, or open one and drop videos on its Terminal window.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
for m in CPU-slower-but-HQ GPU-faster-but-LQ; do
  flag=""; [ "$m" = GPU-faster-but-LQ ] && flag=" --fast"
  osacompile -o "$HERE/HEVC-$m.app" -e "
on open theItems
  set args to \"\"
  repeat with i in theItems
    set args to args & \" \" & quoted form of POSIX path of i
  end repeat
  tell application \"Terminal\"
    activate
    do script \"export PATH=/opt/homebrew/bin:/usr/local/bin:\$PATH; python3 \" & quoted form of \"$ROOT/pixel_hevc.py\" & \"$flag --pause\" & args
  end tell
end open
on run
  tell application \"Terminal\"
    activate
    do script \"export PATH=/opt/homebrew/bin:/usr/local/bin:\$PATH; python3 \" & quoted form of \"$ROOT/pixel_hevc.py\" & \"$flag --pause\"
  end tell
end run"
done
echo "Created droplets in $HERE"
