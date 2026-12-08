# Measurements

## Test setup
- **Source:** Pixel 9 Pro XL, Night Sight Video processed in Google Photos. AV1 Main 10-bit, 2160×3840, BT.2020 HLG (`arib-std-b67`), limited range, VFR ~30 fps, 823 frames, 27.4 s. Video bitrate 12.96 Mbit/s; audio AAC 48 kHz 192 kbit/s.
- **Hardware:** AMD Ryzen 7 5800X, AMD Radeon RX 6800 XT.
- **Software:** FFmpeg 9.1 (gyan.dev full build: libdav1d, libx265, libvmaf), Windows 11.
- **Metrics:** computed against the source, frame by frame, in native 10-bit HLG at full 4K resolution:
  - VMAF with the `vmaf_4k_v0.6.1` model;
  - PSNR-Y;
  - SSIM.

| Variant | Mbit/s | Size vs source | PSNR-Y, dB | SSIM | VMAF 4K | Encode time |
|---|---|---|---|---|---|---|
| x265 slow CRF 14 | 21.7 | 1.68× | 56.1 | 0.9988 | 100.00 | 312 s |
| **x265 slow CRF 16 (CPU default)** | **17.7** | **1.36×** | **54.9** | **0.9985** | **100.00** | 302 s |
| x265 slow CRF 18 | 14.3 | 1.10× | 53.7 | 0.9981 | 99.98 | 299 s |
| x265 slow CRF 20 | 11.4 | 0.88× | 52.3 | 0.9976 | 99.86 | 267 s |
| x265 medium CRF 20 | 9.9 | 0.77× | 51.2 | 0.9972 | 99.46 | 103 s |
| AMF CQP 14/16 | 35.2 | 2.72× | 55.5 | 0.9985 | 100.00 | 13 s |
| **AMF CQP 16/18 (GPU default)** | **25.3** | **1.95×** | **54.2** | **0.9981** | **99.99** | **14 s** |
| AMF CQP 20/22 | 18.2 | 1.41× | 52.2 | 0.9972 | 99.81 | 13 s |
| AMF VBR 25 Mbit/s | 25.8 | 1.99× | 53.1 | 0.9976 | 99.80 | 13 s |
| AMF VBR 35 Mbit/s | 35.2 | 2.72× | 54.6 | 0.9982 | 99.92 | 12 s |
| AMF VBR 50 Mbit/s | 48.2 | 3.72× | 56.2 | 0.9987 | 99.99 | 13 s |
| Google Photos built-in HEVC export | 138 | 10.5× | — | — | — | — |

## Notes
- **VMAF saturates.** For a ~13 Mbit/s AV1 source VMAF stays near 100, so PSNR-Y is the more telling metric here. Above ~50 dB differences are invisible.
- **CRF range.** Values above 18 start to lose detail in dark, noisy night footage. Values below 14 only inflate the file, because the source is already a compressed AV1.
- **Constant quality, not a fixed bitrate.** Constant-quality modes (CRF / CQP) beat fixed-bitrate VBR at equal size.
- **Verified on every output:**
  - HEVC Main10, `hvc1`, BT.2020 / arib-std-b67 / limited range;
  - 823/823 frames;
  - audio MD5 identical to the source;
  - `creation_time` and GPS (`©xyz` after exiftool) present;
  - no green edge stripe (signalstats on the right-most columns).
- **Colour tags.** Passing them via `-x265-params` or letting FFmpeg take them from the decoded frames produced bit-identical files.
- **Google Photos export.** It added a 2-pixel green column at the right edge (U/V ≈ 442/411 vs 567/557 in the source, 10-bit) and had no clean-aperture crop metadata to hide it.
