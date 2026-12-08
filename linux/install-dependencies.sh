#!/usr/bin/env bash
# pixel-hevc: installs Python 3, FFmpeg and ExifTool with the distribution's package manager
# (apt, dnf, pacman or zypper), then checks that FFmpeg can decode AV1 and encode libx265.
# Safe to run again. Add --check to only check, without installing.
set -u
CHECK=0; [ "${1:-}" = "--check" ] && CHECK=1
SUDO=""; [ "$(id -u)" -ne 0 ] && SUDO="sudo"

if [ $CHECK = 0 ]; then
  if command -v apt-get >/dev/null; then
    $SUDO apt-get update && $SUDO apt-get install -y python3 ffmpeg libimage-exiftool-perl
  elif command -v dnf >/dev/null; then
    # Fedora ships "ffmpeg-free" without libx265; the full ffmpeg comes from RPM Fusion.
    if ! rpm -q rpmfusion-free-release >/dev/null 2>&1; then
      echo "Full FFmpeg (with libx265) on Fedora needs the RPM Fusion 'free' repository."
      read -r -p "Enable RPM Fusion free now? [y/N] " a
      case "$a" in y|Y) $SUDO dnf install -y "https://mirrors.rpmfusion.org/free/fedora/rpmfusion-free-release-$(rpm -E %fedora).noarch.rpm";; esac
    fi
    $SUDO dnf install -y python3 perl-Image-ExifTool
    if rpm -q rpmfusion-free-release >/dev/null 2>&1; then
      $SUDO dnf swap -y ffmpeg-free ffmpeg --allowerasing 2>/dev/null || $SUDO dnf install -y ffmpeg --allowerasing
    else
      $SUDO dnf install -y ffmpeg-free
    fi
  elif command -v pacman >/dev/null; then
    $SUDO pacman -Syu --needed --noconfirm python ffmpeg perl-image-exiftool
  elif command -v zypper >/dev/null; then
    $SUDO zypper --non-interactive install python3 ffmpeg exiftool
  else
    echo "Unknown package manager. Install python3, ffmpeg (with libx265 and libdav1d) and exiftool manually."
    exit 1
  fi
fi

echo; echo "== Check"
ok=1; ffok=1
command -v python3 >/dev/null && python3 --version || { echo "python3: NOT FOUND"; ok=0; }
command -v exiftool >/dev/null && echo "exiftool $(exiftool -ver)" || { echo "exiftool: NOT FOUND (optional, but GPS may be incomplete)"; }
if command -v ffmpeg >/dev/null; then
  ffmpeg -hide_banner -version | head -1
  ver=$(ffmpeg -hide_banner -version | head -1 | grep -oE 'version n?[0-9]+\.[0-9]+' | grep -oE '[0-9]+\.[0-9]+')
  if [ -n "$ver" ] && [ "$(printf '%s\n5.1\n' "$ver" | sort -V | head -1)" != "5.1" ]; then
    echo "WARNING: ffmpeg $ver is older than 5.1."; ffok=0
  fi
  ffmpeg -hide_banner -encoders 2>/dev/null | grep -q libx265 || { echo "WARNING: ffmpeg has no libx265 encoder."; ffok=0; }
  ffmpeg -hide_banner -decoders 2>/dev/null | grep -qE 'libdav1d|  av1 ' || { echo "WARNING: ffmpeg has no AV1 decoder."; ffok=0; }
else
  echo "ffmpeg: NOT FOUND"; ffok=0
fi
[ $ffok = 0 ] && echo "Your distribution's FFmpeg is missing something. Use a static build instead: https://johnvansickle.com/ffmpeg/ or https://github.com/BtbN/FFmpeg-Builds/releases (put ffmpeg and ffprobe in ~/.local/bin)."
[ $ok = 1 ] && [ $ffok = 1 ] && echo "All set."
