# Changelog

## 1.4.1 — 2026-12-15
- Android: quality is now one slider with six steps (1×, 1.5×, 2×, 2.5×, 3×, 4×). Above it the step's name, predicted size and ratio, with an (i) that explains the terms; below it the typical VMAF and its measured range. Balanced (2×) is marked Recommended and selected for every new pick.
- Android: the video info shows the full resolution and the frame rate as separate labels, in one row.
- Android: after picking videos the page scrolls to the video list.
- Android: the banner is drawn transparent on the background, in light and dark mode.
- The desktop tool is unchanged since 1.4.0.

## 1.4.0 — 2026-12-15
- **Android app redesigned:** colours from the phone's Material You palette (light and dark), the pixel-art banner, video cards with thumbnail, codec / HDR / resolution / frame-rate labels, length, size and bitrate; the presets as cards with predicted size and the measured VMAF range; size and time estimate before converting; a progress card (%, fps, speed vs real time, time left); a result card with sizes, time, folder and a play button for each copy.
- The video info now shows the frame rate, on desktop and Android (Android shows the measured average, e.g. 29.99 fps).
- New README header.

## 1.3.0 — 2026-12-15
- **Android app** for Pixel phones (Android 13+): pick videos or share them from Google Photos, choose a quality preset (Smaller 1.5× / Balanced 2× / High 3× / Max 4×) with the predicted size and quality shown before converting, and convert in the background on the phone's hardware encoder. No green line, recording time, GPS and Pixel metadata kept, output `HEVC_<name>.mp4` next to the original.
- New icon.

## 1.2.1 — 2026-12-15
- Google Photos showed converted videos at the wrong time (the file's download date). The output now carries the recording time in every place a photo app may look: the video's creation date (as before), an Apple-style creation date with the local UTC offset, and the file's *Date modified* and *Date created* (Windows and macOS).
- New output name: `HEVC_<name>.mp4` instead of `<name>.HEVC.mp4`. With the original `PXL_…` name, Google Photos stacked the copy with the original as another Night Sight / Video Boost version. Videos converted under the old name are still recognised and skipped.

## 1.2.0 — 2026-12-14
- Open a launcher first, then drop videos or folders on its window and press Enter to start.
- After each batch the window asks for the next one, so you can drop more files on it. Input made while a batch is running is discarded, so a new batch starts only after the previous summary. Empty Enter or `Q` closes the window.
- Shorter summary at the end of a batch: counts, total time, size before → after with ratio, average fps. The per-file list is gone (each file's result is already shown above).
- macOS: opening a droplet without files now starts the same interactive window.

## 1.1.0 — 2026-12-13
- New console UI:
  - a header;
  - per video, a live stats line (frame, fps, speed, elapsed, ETA) and a "Video N of M" progress bar with percent, both updated in place;
  - green / yellow / red status colours;
  - a final summary (results per file, total time, sizes) before "Press any key";
  - all times shown as HH:MM:SS;
  - ASCII fallback when the console can't show Unicode or colours.
- Only AV1 videos are accepted. Other or broken files are rejected and left untouched (`--all` removed).
- Ctrl+C cancels cleanly: the running ffmpeg is stopped, the partial file is deleted and the summary is still shown.
- Fixed: on Windows, when a conversion reported a problem, the launcher could run the whole batch a second time with `python` (the `py ... || python ...` fallback).
- Fixed: the GPU mode showed `q=-0.0`. Hardware encoders don't report a quantizer to ffmpeg; the new UI no longer shows it.
- Fixed: "speed" counted the copied audio and ran ahead of the video at the start; it is now based on encoded frames.
- Send to shortcuts now start Python directly, so file names with `& ^ %` and long selections work.
- Checks added:
  - free disk space before each video;
  - display orientation after encoding;
  - ExifTool errors are reported instead of being ignored.
- ExifTool no longer copies geometry, rotation, duration or codec tags from the source.
- Cover-art streams are ignored when detecting the video stream.
- Our own `.HEVC.part/.CHECK` leftovers are ignored when scanning folders.
- ffmpeg runs with `-nostdin`, so key presses in the console can't interfere with it.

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
