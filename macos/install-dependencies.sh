#!/usr/bin/env bash
# pixel-hevc: installs / updates Python, FFmpeg and ExifTool with Homebrew.
# Safe to run again. Add --check to only show what is installed.
set -u
CHECK=0; [ "${1:-}" = "--check" ] && CHECK=1
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

if ! command -v brew >/dev/null; then
  echo "Homebrew is not installed. It is the standard package manager for macOS (https://brew.sh)."
  echo "Official install command:"
  echo '  /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"'
  [ $CHECK = 1 ] && exit 0
  read -r -p "Install Homebrew now? [y/N] " a
  case "$a" in
    y|Y) /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)" || exit 1
         eval "$(/opt/homebrew/bin/brew shellenv 2>/dev/null || /usr/local/bin/brew shellenv)";;
    *) echo "Cancelled."; exit 1;;
  esac
fi

for f in python ffmpeg exiftool; do
  if brew list --formula "$f" >/dev/null 2>&1; then
    echo "== $f: installed"; [ $CHECK = 0 ] && brew upgrade "$f" 2>/dev/null
  else
    echo "== $f: not installed"; [ $CHECK = 0 ] && brew install "$f"
  fi
done

echo; echo "== Check"
python3 --version; ffmpeg -hide_banner -version | head -1; echo "exiftool $(exiftool -ver)"
ffmpeg -hide_banner -encoders 2>/dev/null | grep -q libx265 || echo "WARNING: ffmpeg has no libx265"
ffmpeg -hide_banner -encoders 2>/dev/null | grep -q hevc_videotoolbox && echo "GPU mode: hevc_videotoolbox available"
