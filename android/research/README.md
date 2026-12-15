# Phone encoder measurements (Pixel 9 Pro XL, Tensor G4)

`bitrate-sweep-pixel9proxl.csv`: 14 AV1 HLG videos (Night Sight + Video Boost, 5.8–36 Mb/s),
15 s from the middle of each (cut at a keyframe, no re-encode), converted on the phone with the
Direct pipeline (AV1 hw decoder → HEVC Main10 hw encoder, no GPU step) at 1.0–4.0× the source
video bitrate. VMAF (v0.6.1, 4K, every 3rd frame) and PSNR-Y vs the AV1 source on the PC.
Frames paired by index (`settb=1/30,setpts=N`): pairing by timestamp mismatches frames when the
two files use different time bases.

- Output bitrate is 0.985–1.007× the target: size = mult × source video bitrate × duration (+ audio).
- VMAF per multiplier (min / median / max over the 14 videos):

| mult | VMAF min | median | max | worst-5% frames, median |
|---|---|---|---|---|
| 1.0× | 93.0 | 95.5 | 99.0 | 92.8 |
| 1.5× | 95.2 | 97.3 | 99.7 | 95.2 |
| 2.0× | 96.1 | 98.1 | 99.9 | 96.5 |
| 2.5× | 96.7 | 98.7 | 99.9 | 97.4 |
| 3.0× | 97.1 | 98.9 | 100.0 | 97.7 |
| 4.0× | 97.5 | 99.2 | 100.0 | 98.1 |

- Metadata (source bitrate, NS/VB) does not predict a video's VMAF better than the median table
  (leave-one-out MAE 1.26 vs 1.11 VMAF points).
- Two short probe encodes (1× and 2×) plus `100 − VMAF = d·mult^−k` predict the other
  multipliers to MAE 0.07 (max 0.36) VMAF points, if VMAF can be measured on the phone.
