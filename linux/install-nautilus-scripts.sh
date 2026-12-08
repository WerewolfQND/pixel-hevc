#!/usr/bin/env bash
# Adds right-click > Scripts > HEVC-CPU-slower-but-HQ / HEVC-GPU-faster-but-LQ in GNOME Files (Nautilus).
# Remove later with: rm ~/.local/share/nautilus/scripts/HEVC-*
set -e
D="$HOME/.local/share/nautilus/scripts"; mkdir -p "$D"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
for m in CPU-slower-but-HQ GPU-faster-but-LQ; do
  flag=""; [ "$m" = GPU-faster-but-LQ ] && flag="--fast"
  cat > "$D/HEVC-$m" <<EOS
#!/usr/bin/env bash
CMD='python3 "$ROOT/pixel_hevc.py" $flag "\$@"; read -p "Done. Press Enter to close"'
if command -v gnome-terminal >/dev/null; then gnome-terminal --wait -- bash -c "\$CMD" _ "\$@"
elif command -v konsole >/dev/null; then konsole -e bash -c "\$CMD" _ "\$@"
else x-terminal-emulator -e bash -c "\$CMD" _ "\$@"; fi
EOS
  chmod +x "$D/HEVC-$m"
done
echo "Installed to $D"
