# pixel-hevc

**Convert Google Pixel *Video Boost* / *Night Sight Video* clips (AV1, 10-bit HDR HLG) to HEVC — in one or two clicks, for a whole batch or folder, without visible quality loss and without losing HDR, GPS or dates.**

Pixel's processed Video Boost / Night Sight Video files are AV1 10-bit HLG. Many players, editors, TVs and Apple devices still can't play AV1 well. The built-in "export" in Google Photos makes huge HEVC files (≈10× the AV1 size), drops GPS and — in our tests — adds a 2-pixel green stripe on the right edge.

`pixel-hevc` re-encodes them to HEVC Main10 and keeps:

- 10-bit, BT.2020 primaries, **HLG** transfer (HDR stays HDR)
- every frame and the original variable frame rate timestamps
- audio bit-for-bit (stream copy)
- creation date, GPS location (`©xyz`, the same atom Pixel writes) and Google/Android tags (via exiftool)
- `hvc1` tag (needed by Apple Photos / QuickTime / iOS)

The original files are never modified or overwritten. Output goes next to the source as `<name>.HEVC.mp4`.

## Why this tool

**The problem.** Pixel phones save Video Boost and Night Sight Video results as AV1 10-bit HDR (HLG). Many TVs, editors, older PCs and Apple devices can't play or import AV1. Converting them usually costs you HDR, quality, location data or a lot of disk space.

**Compared with the alternatives** (at the time of writing):

| | pixel-hevc | Google Photos HEVC export | HandBrake |
|---|---|---|---|
| HDR HLG 10-bit | ✅ kept, verified per file | ✅ kept | ⚠️ HDR docs cover HDR10, HDR10+ and Dolby Vision; HLG is not mentioned ([docs](https://github.com/HandBrake/handbrake-docs/blob/master/source/docs/en/latest/technical/hdr.markdown)) |
| Size vs the AV1 original | ~1.4× (measured) | ~10× (138 Mbit/s, measured) | depends on manual settings |
| GPS | ✅ (native Pixel `©xyz` via ExifTool) | ❌ dropped | ⚠️ only with "Passthru common Metadata" enabled ([docs](https://github.com/HandBrake/handbrake-docs/blob/master/source/docs/en/latest/advanced/metadata-passthru.markdown)) |
| Creation date, Google/Android tags | ✅ | ❌ | ❌ not in the passthrough list |
| Audio | bit-exact copy | ✅ | depends on audio settings |
| Picture defects found in testing | none | 2-px green stripe on the right edge | not tested |
| Batch | drag a folder / right-click Send to | one file at a time | a queue entry per file |
| Automatic check of the result | frames, 10-bit, colour tags | ❌ | ❌ |

HandBrake and other general-purpose converters can do excellent work, but you have to configure every setting yourself. pixel-hevc is narrower: its settings were measured on exactly this kind of footage, so there is nothing to tune.

## Two modes

| Launcher | Encoder | Size vs AV1 | Quality (VMAF / PSNR-Y) | Speed (27 s 4K clip) |
|---|---|---|---|---|
| **HEVC-CPU-slower-but-HQ** (default) | libx265 10-bit, preset slow, CRF 16 | ~1.36× | 100.0 / 54.9 dB | ~5 min (Ryzen 7 5800X) |
| **HEVC-GPU-faster-but-LQ** (`--fast`) | AMD AMF / NVIDIA NVENC / Intel QSV / Apple VideoToolbox, 10-bit constant QP | ~1.95× | 99.99 / 54.2 dB | ~15 s (RX 6800 XT) |

Both are visually lossless. Hardware encoders use simpler, fixed-function search, so they need ~40 % more bitrate for the same quality. If no GPU encoder works, `--fast` falls back to libx265 `medium` CRF 18.

Full measurements: [docs/MEASUREMENTS.md](docs/MEASUREMENTS.md).

**GPU support status:** AMD AMF is measured (table above). NVIDIA NVENC, Intel Quick Sync and Apple VideoToolbox are implemented with equivalent 10-bit constant-quality settings, but have not been measured yet.
- NVIDIA needs a GTX 10xx (Pascal) or newer card for 10-bit HEVC, and a current driver.
- The script tests each GPU encoder on a short clip and uses the first one that works, so an unsupported GPU simply falls back to the next option.

## Requirements

- **Python 3.8+**
- **FFmpeg 5.1+** with `libx265` and an AV1 decoder (`libdav1d`) — `ffmpeg` and `ffprobe` in `PATH`
- **ExifTool** (optional, strongly recommended — restores GPS in the native Pixel format)

Every archive includes a dependency installer (step 1 below). It installs or updates all three and checks that FFmpeg has `libx265` and an AV1 decoder. It is safe to run again. Add `--check` to only see what is installed.

| OS | Installer | Uses |
|---|---|---|
| Windows 10/11 | `windows\install-dependencies.bat` | winget: newest `Python.Python.3.x`, `Gyan.FFmpeg`, `OliverBetz.ExifTool` |
| macOS | `bash macos/install-dependencies.sh` | Homebrew. If it is missing, the script shows the official install command and asks first. |
| Linux | `bash linux/install-dependencies.sh` | apt / dnf / pacman / zypper. On Fedora it offers to enable RPM Fusion for the full FFmpeg. |

## Install & use

Download the archive for your OS from **[Releases](https://github.com/WerewolfQND/pixel-hevc/releases/latest)** — `pixel-hevc-<version>-windows.zip`, `-macos.zip` or `-linux.zip` — and unpack it anywhere. Keep the folder structure: the launchers look for `pixel_hevc.py` one level up.

### Windows
1. Run `windows\install-dependencies.bat` once, then close and reopen any open terminal windows.
2. Drag files or a folder onto `windows\HEVC-CPU-slower-but-HQ.bat` or `windows\HEVC-GPU-faster-but-LQ.bat`.
3. Or run `windows\install-sendto.bat` once. Then: select files/folder → right-click → **Send to** → *HEVC-CPU-slower-but-HQ* / *HEVC-GPU-faster-but-LQ*. On Windows 11, Send to is under **Show more options**. `uninstall-sendto.bat` removes it.

### macOS
1. In Terminal: `bash macos/install-dependencies.sh`.
2. Then `bash macos/make-droplets.sh`. This creates two apps in the `macos` folder.
3. Drag videos or folders onto *HEVC-CPU-slower-but-HQ.app* / *HEVC-GPU-faster-but-LQ.app*. You can keep them in the Dock. Progress opens in Terminal.
4. The first time, macOS may ask to allow the app to control Terminal: click **OK**. If Gatekeeper blocks the app: right-click → **Open**.

### Linux (GNOME Files / Nautilus)
1. `bash linux/install-dependencies.sh`
2. `bash linux/install-nautilus-scripts.sh`
3. Select files/folder → right-click → **Scripts** → *HEVC-CPU-slower-but-HQ* / *HEVC-GPU-faster-but-LQ*.

To uninstall: `rm ~/.local/share/nautilus/scripts/HEVC-*`.

### Command line (any OS)
```
python3 pixel_hevc.py [--fast] [--all] <files or folders>...
```
- `--fast` — GPU mode.
- `--all` — also convert non-AV1 videos (by default only AV1 is converted; HEVC files and existing outputs are skipped).
- Folders are scanned non-recursively for `.mp4 .mov .mkv .m4v`.

## Safety checks

After every encode the script compares the output with the source:
- frame count;
- 10-bit pixel format;
- colour transfer and primaries.

If anything differs, the file is kept as `<name>.HEVC.CHECK.mp4` and a warning is printed. Encoding goes to a temporary `.HEVC.part.mp4` first, so an interrupted run never leaves a half-written file under the final name.

## What is *not* preserved
- Google's **C2PA** content credentials. Any re-encode invalidates the signature by design.
- The Google `mett` metadata track (internal, not used by players).

## Tuning
Edit the constants at the top of `pixel_hevc.py`:
- `QUALITY_CRF = 16`. Lower means bigger and higher quality. **18** is ~1.1× the AV1 size at VMAF 99.98. Going above 18 is not recommended; going below 14 only wastes space.
- `GPU` list — GPU encoder options (default constant QP 16/18).

## Building release archives (maintainers)
```
python3 tools/build_release.py v<version>
gh release upload v<version> dist/*.zip --clobber
```
Builds `dist/pixel-hevc-<version>-{windows,macos,linux}.zip` from the given tag: common files plus the platform folder, CRLF for `.bat`, exec bit for `.sh`.

## License
[MIT](LICENSE)
