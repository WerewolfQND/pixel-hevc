#!/usr/bin/env python3
"""pixel_hevc - convert Pixel Video Boost / Night Sight Video (AV1 10-bit HLG) to HEVC.

Usage:  pixel_hevc.py [--fast] [--all] <files or folders>...
  default  quality mode: libx265 10-bit, preset slow, CRF (see QUALITY_CRF)
  --fast   GPU encoder if one works (AMD AMF / NVIDIA NVENC / Intel QSV / Apple VideoToolbox),
           otherwise libx265 preset medium
  --all    also convert non-AV1 videos (by default only AV1 sources are converted)

Output: <name>.HEVC.mp4 next to the source. Sources are never modified or overwritten.
Keeps: 10-bit, BT.2020 + HLG (or whatever the source is tagged with), VFR timestamps, all frames,
audio bit-for-bit, creation date, GPS (exiftool, if installed, copies the remaining tags).
Needs ffmpeg + ffprobe in PATH (exiftool optional but recommended).
"""
import json, os, shutil, subprocess, sys, time

__version__ = "1.0.0"

QUALITY_CRF = 16          # libx265 slow; see docs/MEASUREMENTS.md
FAST_X265_CRF = 18        # fallback when no GPU encoder works
VIDEO_EXT = {".mp4", ".mov", ".mkv", ".m4v"}
SUFFIX = ".HEVC.mp4"

# GPU encoders: (name, args). Quality-targeted (constant QP / quality), 10-bit.
GPU = [
    ("hevc_amf", ["-c:v", "hevc_amf", "-quality", "quality", "-rc", "cqp", "-qp_i", "16", "-qp_p", "18",
                  "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_nvenc", ["-c:v", "hevc_nvenc", "-preset", "p6", "-tune", "hq", "-rc", "constqp", "-qp", "18",
                    "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_qsv", ["-c:v", "hevc_qsv", "-preset", "slower", "-global_quality", "18",
                  "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_videotoolbox", ["-c:v", "hevc_videotoolbox", "-q:v", "75",
                           "-pix_fmt", "p010le", "-profile:v", "main10"]),
]


def tool(name):
    p = shutil.which(name)
    if not p and sys.platform == "darwin":
        for d in ("/opt/homebrew/bin", "/usr/local/bin"):
            if os.path.exists(os.path.join(d, name)):
                return os.path.join(d, name)
    return p


FFMPEG, FFPROBE, EXIFTOOL = tool("ffmpeg"), tool("ffprobe"), tool("exiftool")


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", **kw)


def probe(path):
    r = run([FFPROBE, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", path])
    return json.loads(r.stdout or "{}")


def vstream(info):
    return next((s for s in info.get("streams", []) if s.get("codec_type") == "video"), None)


def count_frames(path):
    r = run([FFPROBE, "-v", "error", "-select_streams", "v:0", "-count_packets",
             "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0", path])
    try:
        return int(r.stdout.strip().split(",")[0])
    except ValueError:
        return -1


def color_args(v):
    """Pass the source colour tags explicitly (encoder VUI)."""
    a = []
    for k, opt in (("color_primaries", "-color_primaries"), ("color_transfer", "-color_trc"),
                   ("color_space", "-colorspace"), ("color_range", "-color_range")):
        val = v.get(k)
        if val and val != "unknown":
            a += [opt, val]
    return a


def x265_args(v, crf, preset):
    p = ["log-level=error"]
    m = {"color_primaries": "colorprim", "color_transfer": "transfer", "color_space": "colormatrix"}
    for k, xk in m.items():
        val = v.get(k)
        if val and val != "unknown":
            p.append(f"{xk}={val}")
    if v.get("color_range") == "pc":
        p.append("range=full")
    elif v.get("color_range") == "tv":
        p.append("range=limited")
    pix = "yuv420p10le"
    return ["-c:v", "libx265", "-preset", preset, "-crf", str(crf), "-pix_fmt", pix,
            "-profile:v", "main10", "-x265-params", ":".join(p)]


_gpu_cache = None


def pick_gpu():
    global _gpu_cache
    if _gpu_cache is not None:
        return _gpu_cache
    _gpu_cache = False
    for name, args in GPU:
        r = run([FFMPEG, "-hide_banner", "-v", "error", "-f", "lavfi", "-i",
                 "testsrc2=s=1280x720:d=0.2", "-frames:v", "3"] + args + ["-f", "null", "-"])
        if r.returncode == 0:
            _gpu_cache = (name, args)
            break
    return _gpu_cache


def convert(src, fast, conv_all):
    base = src[:-len(os.path.splitext(src)[1])]
    if src.endswith(SUFFIX):
        return "skip (already output)"
    dst = base + SUFFIX
    if os.path.exists(dst):
        return "skip (exists: %s)" % os.path.basename(dst)
    info = probe(src)
    v = vstream(info)
    if not v:
        return "skip (no video)"
    if v.get("codec_name") == "hevc":
        return "skip (already HEVC)"
    if v.get("codec_name") != "av1" and not conv_all:
        return "skip (%s, not AV1; use --all)" % v.get("codec_name")

    if fast:
        g = pick_gpu()
        if g:
            enc_name, enc = g[0], g[1] + color_args(v)
        else:
            enc_name, enc = "libx265 medium", x265_args(v, FAST_X265_CRF, "medium") + color_args(v)
    else:
        enc_name, enc = f"libx265 slow CRF{QUALITY_CRF}", x265_args(v, QUALITY_CRF, "slow") + color_args(v)

    tmp = base + ".HEVC.part.mp4"
    cmd = [FFMPEG, "-hide_banner", "-v", "error", "-stats", "-y", "-i", src,
           "-map", "0:v:0", "-map", "0:a?", "-c:a", "copy", "-map_metadata", "0",
           "-fps_mode", "passthrough"] + enc + ["-tag:v", "hvc1", "-movflags", "+faststart+use_metadata_tags", tmp]
    print(f"  encoder: {enc_name}")
    t = time.time()
    r = subprocess.run(cmd)
    if r.returncode != 0:
        if os.path.exists(tmp):
            os.remove(tmp)
        return "FAILED (ffmpeg exit %d)" % r.returncode

    # verification: frame count, 10-bit, colour tags
    ov = vstream(probe(tmp)) or {}
    problems = []
    fs, fo = count_frames(src), count_frames(tmp)
    if fs != fo:
        problems.append(f"frames {fo} != {fs}")
    if "10" not in ov.get("pix_fmt", ""):
        problems.append("not 10-bit: " + ov.get("pix_fmt", "?"))
    for k in ("color_transfer", "color_primaries"):
        if v.get(k) and ov.get(k) != v.get(k):
            problems.append(f"{k} {ov.get(k)} != {v.get(k)}")
    if problems:
        os.replace(tmp, base + ".HEVC.CHECK.mp4")
        return "WARNING: " + "; ".join(problems) + " (kept as .HEVC.CHECK.mp4)"

    if EXIFTOOL:  # restore GPS (©xyz), Google/Android keys, dates exactly as in the source
        run([EXIFTOOL, "-q", "-q", "-overwrite_original", "-tagsFromFile", src, "-all:all", "-unsafe", tmp])
    os.replace(tmp, dst)
    st = os.stat(src)
    os.utime(dst, (st.st_atime, st.st_mtime))
    mb_s, mb_d = st.st_size / 1e6, os.path.getsize(dst) / 1e6
    return f"OK {os.path.basename(dst)}  {mb_s:.0f} MB -> {mb_d:.0f} MB, {time.time() - t:.0f}s" + \
        ("" if EXIFTOOL else "  (exiftool not found: GPS may be incomplete)")


def collect(paths):
    out = []
    for p in paths:
        if os.path.isdir(p):
            for f in sorted(os.listdir(p)):
                fp = os.path.join(p, f)
                if os.path.isfile(fp) and os.path.splitext(f)[1].lower() in VIDEO_EXT:
                    out.append(fp)
        elif os.path.isfile(p):
            out.append(p)
    return out


def main():
    try:
        sys.stdout.reconfigure(errors="replace")
    except AttributeError:
        pass
    args = sys.argv[1:]
    fast = "--fast" in args
    conv_all = "--all" in args
    paths = [a for a in args if not a.startswith("--")]
    if not FFMPEG or not FFPROBE:
        print("ffmpeg/ffprobe not found in PATH. See README.")
        return 2
    files = collect(paths)
    if not files:
        print(__doc__)
        return 1
    print(f"{len(files)} file(s), mode: {'FAST' if fast else 'QUALITY'}")
    bad = 0
    for i, f in enumerate(files, 1):
        print(f"[{i}/{len(files)}] {os.path.basename(f)}")
        res = convert(f, fast, conv_all)
        bad += res.startswith(("FAILED", "WARNING"))
        print("  " + res)
    print("Done." if not bad else f"Done, {bad} problem(s).")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
