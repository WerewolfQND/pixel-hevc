# Changelog

## 1.0.1 — 2026-12-08
- New: dependency installers in every archive.
  - Windows `install-dependencies.bat` uses winget: newest Python 3.x, FFmpeg full build, ExifTool.
  - macOS `install-dependencies.sh` uses Homebrew and asks before installing Homebrew itself.
  - Linux `install-dependencies.sh` supports apt / dnf / pacman / zypper and checks FFmpeg for libx265 and AV1.
  - All support `--check`.
- Release archives are now built per platform with `tools/build_release.py`.
- README: download from Releases; install steps per OS; GPU support status.

## 1.0.0 — 2026-12-08
- First release: CPU (libx265 slow CRF 16) and GPU (AMF / NVENC / QSV / VideoToolbox) modes.
- Keeps 10-bit HLG, VFR timestamps, audio stream, creation date, GPS and Google/Android tags.
- Per-file verification (frames, bit depth, colour tags).
- Launchers: Windows (drag-and-drop, Send to), macOS (droplet apps), Linux (Nautilus scripts).
