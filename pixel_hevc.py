#!/usr/bin/env python3
"""pixel_hevc - convert Pixel Video Boost / Night Sight Video (AV1 10-bit HLG) to HEVC.

Usage:  pixel_hevc.py [--fast] [--pause] [<files or folders>...]
  default  CPU mode: libx265 10-bit, preset slow, CRF 16 (best quality, smallest files)
  --fast   GPU mode: AMD AMF / NVIDIA NVENC / Intel QSV / Apple VideoToolbox, 10-bit
           (falls back to libx265 preset medium if no GPU encoder works)
  --pause  interactive: after each batch, ask for the next one (used by the launchers)

Started without files in a terminal, it asks you to drop videos or folders on the window.

Only AV1 videos are accepted; anything else is listed as rejected and left alone.
Output: HEVC_<name>.mp4 next to the source. Sources are never modified or overwritten.
Keeps: 10-bit, BT.2020 + HLG (or whatever the source is tagged with), orientation, VFR timestamps,
all frames, audio bit-for-bit, creation date, GPS (exiftool copies the remaining tags).
Needs ffmpeg + ffprobe in PATH (exiftool optional but recommended).
"""
import json, os, shutil, subprocess, sys, threading, time
from datetime import datetime

__version__ = "1.4.1"

QUALITY_CRF = 16          # libx265 slow; see docs/MEASUREMENTS.md
FAST_X265_CRF = 18        # fallback when no GPU encoder works
VIDEO_EXT = {".mp4", ".mov", ".mkv", ".m4v", ".webm"}
PREFIX = "HEVC_"           # HEVC_<original name>.mp4: a separate item in Google Photos, not stacked with the original
OUR_SUFFIXES = (".hevc.mp4", ".hevc.part.mp4", ".hevc.check.mp4")   # names used up to 1.2.0
SPACE_FACTOR = 3.5        # free space needed, as a multiple of the source size (output + exiftool copy)

# GPU encoders: (ffmpeg name, label, args). Quality-targeted (constant QP / quality), 10-bit.
GPU = [
    ("hevc_amf", "AMD AMF", ["-c:v", "hevc_amf", "-quality", "quality", "-rc", "cqp",
                             "-qp_i", "16", "-qp_p", "18", "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_nvenc", "NVIDIA NVENC", ["-c:v", "hevc_nvenc", "-preset", "p6", "-tune", "hq", "-rc", "constqp",
                                    "-qp", "18", "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_qsv", "Intel Quick Sync", ["-c:v", "hevc_qsv", "-preset", "slower", "-global_quality", "18",
                                      "-pix_fmt", "p010le", "-profile:v", "main10"]),
    ("hevc_videotoolbox", "Apple VideoToolbox", ["-c:v", "hevc_videotoolbox", "-q:v", "75",
                                                 "-pix_fmt", "p010le", "-profile:v", "main10"]),
]

# exiftool: copy every tag from the source, except the ones that describe the new video stream
# (geometry/rotation, durations, codec, encoder) - those must stay as ffmpeg wrote them.
EXIF_EXCLUDE = ["Rotation", "MatrixStructure", "ImageWidth", "ImageHeight", "SourceImageWidth",
                "SourceImageHeight", "Duration", "TrackDuration", "MediaDuration", "CompressorID",
                "CompressorName", "BitDepth", "VideoFrameRate", "Encoder", "HandlerType",
                "MediaDataSize", "MediaDataOffset", "TimeScale", "MediaTimeScale"]


# --------------------------------------------------------------------------------------- console

def _enable_vt():
    """Turn on ANSI escape processing in the Windows console. True if escapes will work."""
    if os.name != "nt":
        return True
    try:
        import ctypes
        k = ctypes.windll.kernel32
        h = k.GetStdHandle(-11)
        mode = ctypes.c_uint32()
        if not k.GetConsoleMode(h, ctypes.byref(mode)):
            return False
        return bool(k.SetConsoleMode(h, mode.value | 0x0004))
    except Exception:
        return False


class Term:
    def __init__(self):
        for s in (sys.stdout, sys.stderr):
            try:
                s.reconfigure(errors="replace")
            except AttributeError:
                pass
        self.tty = sys.stdout.isatty()
        self.ansi = self.tty and _enable_vt() and os.environ.get("TERM") != "dumb"
        self.color = self.ansi and "NO_COLOR" not in os.environ
        try:
            "█░═║╔╗╚╝─✔✘⚠→·×".encode(sys.stdout.encoding or "ascii")
            self.uni = True
        except (UnicodeEncodeError, LookupError):
            self.uni = False
        self.live_lines = 0
        self.last_bar = ""

    # symbols with ASCII fallbacks
    def sym(self, u, a):
        return u if self.uni else a

    def paint(self, text, color):
        codes = {"green": "32", "yellow": "33", "red": "31", "gray": "90", "cyan": "36", "bold": "1"}
        return f"\x1b[{codes[color]}m{text}\x1b[0m" if self.color else text

    def width(self):
        return max(40, shutil.get_terminal_size((100, 25)).columns - 1)

    def fit(self, text, width=None):
        w = width or self.width()
        return text if len(text) <= w else text[:w - 1] + self.sym("…", "~")

    def print(self, text="", color=None):
        print(self.paint(text, color) if color else text, flush=True)

    # live area: a few lines rewritten in place while a video is encoding
    def live(self, lines):
        """lines: list of (text, color). Rewrites the previous live block in place."""
        if self.ansi:
            out = ""
            if self.live_lines:
                out += f"\x1b[{self.live_lines}A"
            for text, color in lines:
                t = self.fit(text)
                out += "\x1b[2K" + (self.paint(t, color) if color else t) + "\n"
            sys.stdout.write(out)
            sys.stdout.flush()
            self.live_lines = len(lines)
        elif self.tty:  # no ANSI: one line, rewritten with \r
            text, _ = lines[-1]
            sys.stdout.write("\r" + self.fit(text).ljust(self.width()))
            sys.stdout.flush()
            self.live_lines = -1

    def end_live(self, lines):
        """Replace the live block with its final lines and keep them."""
        if self.ansi:
            self.live(lines)
        else:
            if self.live_lines == -1:
                sys.stdout.write("\r" + " " * self.width() + "\r")
            for text, color in lines:
                self.print(self.fit(text), color)
        self.live_lines = 0

    def bar(self, frac, width):
        frac = min(max(frac, 0.0), 1.0)
        full = int(round(frac * width))
        return self.sym("█", "#") * full + self.sym("░", "-") * (width - full)


T = None  # Term instance, created in main()


def hms(seconds):
    if seconds is None or seconds != seconds or seconds < 0:
        return "--:--:--"
    s = int(round(seconds))
    return f"{s // 3600:02d}:{s % 3600 // 60:02d}:{s % 60:02d}"


def size_mb(n):
    return f"{n / 1e9:.2f} GB" if n >= 1e9 else f"{n / 1e6:.1f} MB"


# ---------------------------------------------------------------------------------------- tools

def tool(name):
    p = shutil.which(name)
    if not p and sys.platform == "darwin":
        for d in ("/opt/homebrew/bin", "/usr/local/bin"):
            if os.path.exists(os.path.join(d, name)):
                return os.path.join(d, name)
    return p


FFMPEG, FFPROBE, EXIFTOOL = tool("ffmpeg"), tool("ffprobe"), tool("exiftool")


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace",
                          stdin=subprocess.DEVNULL, **kw)


def probe(path):
    r = run([FFPROBE, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", path])
    try:
        return json.loads(r.stdout or "{}")
    except json.JSONDecodeError:
        return {}


def vstream(info):
    """First real video stream (cover art / attached pictures are ignored)."""
    for s in info.get("streams", []):
        if s.get("codec_type") == "video" and not s.get("disposition", {}).get("attached_pic"):
            return s
    return None


def count_frames(path):
    r = run([FFPROBE, "-v", "error", "-select_streams", "v:0", "-count_packets",
             "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0", path])
    try:
        return int(r.stdout.strip().split(",")[0])
    except ValueError:
        return -1


def rotation(v):
    for sd in v.get("side_data_list", []) or []:
        if "rotation" in sd:
            try:
                return int(float(sd["rotation"])) % 360
            except (TypeError, ValueError):
                pass
    return 0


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
    return ["-c:v", "libx265", "-preset", preset, "-crf", str(crf), "-pix_fmt", "yuv420p10le",
            "-profile:v", "main10", "-x265-params", ":".join(p)]


def pick_encoder(fast):
    """(label, args_builder) for the whole batch."""
    if not fast:
        return f"CPU {T.sym('·', '-')} libx265 slow, CRF {QUALITY_CRF} (best quality, smallest files)", \
            lambda v: x265_args(v, QUALITY_CRF, "slow")
    for name, label, args in GPU:
        # 10-bit test clip, same pixel format and profile as the real encode
        r = run([FFMPEG, "-hide_banner", "-v", "error", "-nostdin", "-f", "lavfi", "-i",
                 "testsrc2=s=1280x720:d=0.2", "-frames:v", "3"] + args + ["-f", "null", "-"])
        if r.returncode == 0:
            return f"GPU {T.sym('·', '-')} {label} ({name}), constant quality 10-bit", lambda v, a=args: list(a)
    return f"GPU not available {T.sym('→', '->')} CPU libx265 medium, CRF {FAST_X265_CRF}", \
        lambda v: x265_args(v, FAST_X265_CRF, "medium")


def describe(v, info):
    bits = "10-bit" if "10" in (v.get("pix_fmt") or "") else "8-bit"
    trc = {"arib-std-b67": "HLG", "smpte2084": "PQ"}.get(v.get("color_transfer"), "SDR")
    w, h = v.get("width", 0), v.get("height", 0)
    if rotation(v) in (90, 270):
        w, h = h, w
    dur = float(info.get("format", {}).get("duration") or v.get("duration") or 0)
    fps = ""
    try:
        n, d = (v.get("avg_frame_rate") or "0/0").split("/")
        if float(d) > 0 and float(n) > 0:
            fps = f" {T.sym('·', '|')} " + f"{float(n) / float(d):.2f}".rstrip("0").rstrip(".") + " fps"
    except ValueError:
        pass
    return f"{(v.get('codec_name') or '?').upper()} {bits} {trc} {T.sym('·', '|')} {w}x{h}{fps} " \
           f"{T.sym('·', '|')} {hms(dur)}"


# -------------------------------------------------------------------------------------- convert

class Cancelled(Exception):
    pass


class Result:
    def __init__(self, src):
        self.src = src
        self.status = "skip"     # ok | warn | fail | skip | reject | cancel
        self.msg = ""
        self.secs = 0.0
        self.in_size = os.path.getsize(src) if os.path.exists(src) else 0
        self.out_size = 0
        self.fps = None


def encode(cmd, total_frames, duration, idx, total, name):
    """Run ffmpeg with -progress, draw the live block. Returns (returncode, stderr_text, avg_fps)."""
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL,
                            text=True, encoding="utf-8", errors="replace", bufsize=1)
    err = []
    th = threading.Thread(target=lambda: err.extend(proc.stderr.readlines()), daemon=True)
    th.start()
    t0 = time.time()
    st = {}
    last_draw = 0.0
    dot = T.sym("·", "|")

    def draw(final=False):
        el = time.time() - t0
        frame = int(st.get("frame", "0") or 0)
        try:
            out_t = int(st.get("out_time_us", "0")) / 1e6
        except ValueError:
            out_t = 0.0
        if total_frames > 0:
            frac = frame / total_frames
        else:
            frac = out_t / duration if duration else 0.0
        frac = min(frac, 1.0)
        fps = frame / el if el > 0 else 0.0
        media_t = frac * duration if duration else out_t
        speed = media_t / el if el > 0 else 0.0
        eta = (el * (1 - frac) / frac) if frac > 0.01 else None
        frames_txt = f"frame {frame}/{total_frames}" if total_frames > 0 else f"frame {frame}"
        stats = f"   {frames_txt} {dot} {fps:.1f} fps {dot} speed {speed:.2f}x {dot} " \
                f"elapsed {hms(el)} {dot} ETA {hms(eta)}"
        label = f"   Video {idx} of {total}  "
        pct = f" {frac * 100:5.1f}%"
        bw = max(10, min(40, T.width() - len(label) - len(pct)))
        T.last_bar = label + T.bar(frac, bw) + pct
        T.live([(stats, None), (T.last_bar, "yellow")])
        return fps

    T.last_bar = f"   Video {idx} of {total}  " + T.bar(0, 30) + "   0.0%"
    T.live([(f"   starting {dot} ETA --:--:--", None), (T.last_bar, "yellow")])
    avg_fps = None
    try:
        for line in proc.stdout:
            k, _, val = line.strip().partition("=")
            st[k] = val
            if k == "progress":
                now = time.time()
                if now - last_draw > 0.25 or val == "end":
                    avg_fps = draw()
                    last_draw = now
        proc.wait()
    except KeyboardInterrupt:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
        raise Cancelled()
    th.join(timeout=5)
    return proc.returncode, "".join(err).strip(), avg_fps


def out_names(src):
    """HEVC_<name>.mp4, its temporary .part file and the .CHECK name used when a check fails."""
    d, base = os.path.split(src)
    stem = PREFIX + os.path.splitext(base)[0]
    return (os.path.join(d, stem + ".mp4"), os.path.join(d, stem + ".part.mp4"),
            os.path.join(d, stem + ".CHECK.mp4"))


def capture_time(info, src):
    """Recording time (UTC epoch seconds) from the source's creation_time; file time as a fallback."""
    t = (info.get("format", {}).get("tags", {}) or {}).get("creation_time")
    if t:
        try:
            from datetime import datetime, timezone
            ts = datetime.strptime(t[:19], "%Y-%m-%dT%H:%M:%S").replace(tzinfo=timezone.utc).timestamp()
            if ts > 86400 * 366:      # not the 1904/1970 "zero" date
                return ts
        except ValueError:
            pass
    return os.stat(src).st_mtime


def convert(src, idx, total, enc_label, enc_builder):
    r = Result(src)
    name = os.path.basename(src)
    dst, tmp, chk = out_names(src)
    shot = 0.0
    old_dst = os.path.splitext(src)[0] + ".HEVC.mp4"   # 1.2.0 and earlier
    ok_s, bad_s, warn_s, skip_s = T.sym("✔", "OK"), T.sym("✘", "X"), T.sym("⚠", "!"), T.sym("–", "-")
    head = f"[{idx}/{total}] {name}"

    info = probe(src)
    v = vstream(info)
    shot = capture_time(info, src) if info else 0.0
    if not v:
        r.status, r.msg = "reject", "not a readable video"
        T.print(T.fit(f"{head}  {bad_s} rejected: {r.msg}"), "red")
        return r
    if v.get("codec_name") != "av1":
        r.status, r.msg = "reject", f"not AV1 ({v.get('codec_name')})"
        T.print(T.fit(f"{head}  {bad_s} rejected: {r.msg}"), "red")
        return r
    if os.path.exists(dst) or os.path.exists(old_dst):
        r.status, r.msg = "skip", "already converted"
        done = dst if os.path.exists(dst) else old_dst
        T.print(T.fit(f"{head}  {skip_s} skipped: {os.path.basename(done)} already exists"), "gray")
        return r
    free = shutil.disk_usage(os.path.dirname(os.path.abspath(src))).free
    if free < r.in_size * SPACE_FACTOR:
        r.status, r.msg = "fail", f"not enough disk space ({size_mb(free)} free)"
        T.print(T.fit(f"{head}  {bad_s} {r.msg}"), "red")
        return r

    T.print(T.fit(head), "bold")
    T.print(T.fit(f"   {describe(v, info)}  {T.sym('→', '->')}  {enc_label}"), "gray")
    total_frames = count_frames(src)
    duration = float(info.get("format", {}).get("duration") or 0)
    enc = enc_builder(v) + color_args(v)
    cmd = [FFMPEG, "-hide_banner", "-v", "error", "-nostdin", "-nostats", "-progress", "pipe:1",
           "-stats_period", "0.5", "-y", "-i", src,
           "-map", "0:v:0", "-map", "0:a?", "-c:a", "copy", "-map_metadata", "0",
           "-fps_mode", "passthrough"] + enc + \
          ["-tag:v", "hvc1", "-movflags", "+faststart+use_metadata_tags", tmp]
    t0 = time.time()
    try:
        code, err, r.fps = encode(cmd, total_frames, duration, idx, total, name)
    except Cancelled:
        if os.path.exists(tmp):
            os.remove(tmp)
        r.status, r.msg, r.secs = "cancel", "cancelled by user", time.time() - t0
        T.end_live([(f"   {bad_s} Cancelled after {hms(r.secs)} {T.sym('·', '|')} partial file removed", "red"),
                    (T.last_bar, "red")])
        raise
    r.secs = time.time() - t0
    if code != 0:
        if os.path.exists(tmp):
            os.remove(tmp)
        r.status = "fail"
        r.msg = (err.splitlines() or [f"ffmpeg exit code {code}"])[-1]
        T.end_live([(f"   {bad_s} FAILED after {hms(r.secs)}: {r.msg}", "red"), (T.last_bar, "red")])
        return r

    # verification: frame count, 10-bit, colour tags, orientation
    ov = vstream(probe(tmp)) or {}
    problems = []
    fo = count_frames(tmp)
    if total_frames != fo:
        problems.append(f"frames {fo} vs {total_frames}")
    if "10" not in (ov.get("pix_fmt") or ""):
        problems.append("not 10-bit (" + (ov.get("pix_fmt") or "?") + ")")
    for k in ("color_transfer", "color_primaries"):
        if v.get(k) and v.get(k) != "unknown" and ov.get(k) != v.get(k):
            problems.append(f"{k} {ov.get(k)} vs {v.get(k)}")

    meta_note = ""
    if EXIFTOOL:  # restore GPS (©xyz), Google/Android keys and dates exactly as in the source
        cmd = [EXIFTOOL, "-q", "-q", "-m", "-overwrite_original", "-tagsFromFile", src, "-all:all", "-unsafe"]
        cmd += [f"--{t}" for t in EXIF_EXCLUDE]
        # Apple-style creation date with the local UTC offset: read by Google Photos and others
        # that ignore the MP4 movie header date
        local = datetime.fromtimestamp(shot).astimezone()
        cmd += [f"-Keys:CreationDate={local.strftime('%Y:%m:%d %H:%M:%S%z')[:-2]}:{local.strftime('%z')[-2:]}", tmp]
        er = run(cmd)
        if er.returncode != 0:
            problems.append("metadata copy failed: " + (er.stderr.strip().splitlines() or ["exiftool error"])[-1])
    else:
        meta_note = "  (exiftool not found: GPS may be incomplete)"

    def disp(s):
        w, h = s.get("width", 0), s.get("height", 0)
        return (h, w) if rotation(s) in (90, 270) else (w, h)
    ov2 = vstream(probe(tmp)) or {}
    if disp(ov2) != disp(v):
        problems.append(f"orientation {disp(ov2)} vs {disp(v)}")

    r.out_size = os.path.getsize(tmp)
    ratio = f"{r.out_size / r.in_size:.2f}{T.sym('×', 'x')}" if r.in_size else ""
    sizes = f"{size_mb(r.in_size)} {T.sym('→', '->')} {size_mb(r.out_size)} ({ratio})"
    bar_done = f"   Video {idx} of {total}  " + T.bar(1.0, max(10, min(40, T.width() - 24))) + "  100%"
    if problems:
        os.replace(tmp, chk)
        set_file_dates(chk, shot)
        r.status, r.msg = "warn", "; ".join(problems)
        T.end_live([(f"   {warn_s} Check failed: {r.msg} {T.sym('→', '->')} kept as {os.path.basename(chk)}", "red"),
                    (bar_done, "red")])
        return r
    os.replace(tmp, dst)
    set_file_dates(dst, shot)
    r.status = "ok"
    fps_txt = f" {T.sym('·', '|')} {r.fps:.1f} fps" if r.fps else ""
    T.end_live([(f"   {ok_s} Done in {hms(r.secs)}{fps_txt} {T.sym('·', '|')} {sizes} {T.sym('·', '|')} "
                 f"checks OK{meta_note}", "green"), (bar_done, "green")])
    return r


def set_file_dates(dst, ts):
    """Set the file's modified and (Windows/macOS) created date to the recording time.
    Google Photos falls back to the file date when it does not read the date inside the video,
    and a re-encoded file would otherwise carry the download/conversion time."""
    os.utime(dst, (ts, ts))
    try:
        if os.name == "nt":
            import ctypes
            from ctypes import wintypes
            k32 = ctypes.windll.kernel32
            k32.CreateFileW.restype = wintypes.HANDLE
            ft = int(ts * 10_000_000) + 116444736000000000
            c = wintypes.FILETIME(ft & 0xFFFFFFFF, ft >> 32)
            h = k32.CreateFileW(dst, 0x100, 0x7, None, 3, 0x80, None)  # FILE_WRITE_ATTRIBUTES, OPEN_EXISTING
            if h and h != wintypes.HANDLE(-1).value:
                k32.SetFileTime(h, ctypes.byref(c), None, None)
                k32.CloseHandle(h)
        elif sys.platform == "darwin" and EXIFTOOL:
            stamp = time.strftime("%Y:%m:%d %H:%M:%S", time.localtime(ts))
            run([EXIFTOOL, "-q", "-q", "-m", "-overwrite_original", f"-FileCreateDate={stamp}", dst])
            os.utime(dst, (ts, ts))
    except Exception:
        pass


# ------------------------------------------------------------------------------------- batch

def collect(paths):
    out, seen = [], set()
    for p in paths:
        p = os.path.abspath(p)
        if os.path.isdir(p):
            items = [os.path.join(p, f) for f in sorted(os.listdir(p), key=str.lower)]
            items = [f for f in items if os.path.isfile(f) and os.path.splitext(f)[1].lower() in VIDEO_EXT]
        elif os.path.isfile(p):
            items = [p]
        else:
            continue
        for f in items:
            if f.lower().endswith(OUR_SUFFIXES) or os.path.basename(f).upper().startswith(PREFIX):   # our own outputs
                continue
            key = os.path.normcase(f)
            if key not in seen:
                seen.add(key)
                out.append(f)
    return out


def header(enc_label):
    w = min(T.width(), 78)
    tl, tr, bl, br, hz, vt = (T.sym(c, a) for c, a in
                              (("╔", "+"), ("╗", "+"), ("╚", "+"), ("╝", "+"), ("═", "="), ("║", "|")))
    lines = [f"pixel-hevc {__version__}  {T.sym('·', '-')}  Pixel AV1 HDR {T.sym('→', '->')} HEVC 10-bit, "
             f"no visible loss",
             f"Mode: {enc_label}",
             f"Output: {PREFIX}<name>.mp4 next to each source {T.sym('·', '-')} originals are never changed"]
    T.print(tl + hz * (w - 2) + tr, "cyan")
    for ln in lines:
        ln = T.fit(ln, w - 4)
        T.print(vt + " " + ln.ljust(w - 4) + " " + vt, "cyan")
    T.print(bl + hz * (w - 2) + br, "cyan")


def report(results, total_secs, cancelled, batch_no):
    """Short summary: counts, time, sizes. Per-file lines are already shown above."""
    w = min(T.width(), 78)
    hz, dot, arrow = T.sym("═", "="), T.sym("·", "|"), T.sym("→", "->")
    count = {k: sum(1 for r in results if r.status == k) for k in ("ok", "warn", "fail", "reject", "skip", "cancel")}
    ok_s, bad_s, skip_s = T.sym("✔", "OK"), T.sym("✘", "X"), T.sym("–", "-")
    attention = count["warn"] + count["fail"]
    T.print()
    T.print(hz * w, "cyan")
    T.print(f" SUMMARY {dot} batch {batch_no}", "bold")
    parts = [(f"{ok_s} {count['ok']} converted", "green")]
    if attention:
        parts.append((f"{bad_s} {attention} need attention", "red"))
    if count["reject"]:
        parts.append((f"{bad_s} {count['reject']} rejected (not AV1)", "red"))
    if count["skip"]:
        parts.append((f"{skip_s} {count['skip']} already done", "gray"))
    if count["cancel"]:
        parts.append((f"{bad_s} cancelled", "red"))
    print(" " + "   ".join(T.paint(t, c) for t, c in parts), flush=True)
    done = [r for r in results if r.status == "ok"]
    line = f" Time {hms(total_secs)}"
    if done:
        insz, outsz = sum(r.in_size for r in done), sum(r.out_size for r in done)
        fps = [r.fps for r in done if r.fps]
        line += f" {dot} {size_mb(insz)} {arrow} {size_mb(outsz)} ({outsz / insz:.2f}{T.sym('×', 'x')})"
        if fps:
            line += f" {dot} avg {sum(fps) / len(fps):.1f} fps"
    T.print(line)
    bad = attention + count["reject"] + count["cancel"]
    if cancelled:
        T.print(" Cancelled. Finished videos are kept; the interrupted one was removed.", "red")
    elif bad:
        T.print(" Some videos need attention: see the red lines above.", "red")
    elif count["ok"]:
        T.print(" All videos converted successfully.", "green")
    else:
        T.print(" Nothing new to convert.", "gray")
    T.print(hz * w, "cyan")
    return bad


# --------------------------------------------------------------------------------- interactive

def flush_input():
    """Throw away anything typed or dropped while a batch was running."""
    try:
        if os.name == "nt":
            import msvcrt
            while msvcrt.kbhit():
                msvcrt.getwch()
        else:
            import termios
            termios.tcflush(sys.stdin.fileno(), termios.TCIFLUSH)
    except Exception:
        pass


def parse_drop(text):
    """Split what a terminal pastes when files are dropped on it into paths."""
    text = text.strip()
    if text.startswith("& "):          # PowerShell-style drop
        text = text[2:]
    if os.name == "nt":                # "C:\a b\x.mp4" C:\y.mp4  (quotes only around paths with spaces)
        import re
        parts = [a if a else b for a, b in re.findall(r'"([^"]*)"|(\S+)', text)]
    else:                              # macOS: My\ File.mp4 or 'My File.mp4'; Linux: 'My File.mp4'
        import shlex
        try:
            parts = shlex.split(text)
        except ValueError:
            parts = text.split()
    out = []
    for p in parts:
        p = p.strip().strip("'\"")
        if p.lower().startswith("file://"):
            from urllib.parse import unquote, urlparse
            p = unquote(urlparse(p).path)
            if os.name == "nt" and len(p) > 2 and p[0] == "/" and p[2] == ":":
                p = p[1:]
        if p:
            out.append(p)
    return out


def ask_for_files():
    """Prompt until the user drops something usable. Returns a list of files, or None to quit."""
    while True:
        flush_input()
        T.print()
        T.print(f"{T.sym('▶', '>')} Drop AV1 videos or a folder on this window and press Enter "
                f"(empty Enter or Q to quit).", "cyan")
        try:
            line = input("> ")
        except (EOFError, KeyboardInterrupt):
            print()
            return None
        if line.strip().lower() in ("", "q", "quit", "exit"):
            return None
        paths = parse_drop(line)
        missing = [p for p in paths if not os.path.exists(p)]
        for p in missing:
            T.print(T.fit(f"  {T.sym('✘', 'X')} not found: {p}"), "red")
        files = collect([p for p in paths if os.path.exists(p)])
        if files:
            return files
        if not missing:
            T.print(f"  {T.sym('✘', 'X')} no video files there (.mp4 .mov .mkv .m4v .webm)", "red")


def run_batch(files, batch_no, enc_label, enc_builder):
    """Convert one batch, print its summary. Returns (problems, cancelled)."""
    w = min(T.width(), 78)
    T.print()
    T.print(T.fit(f"{T.sym('─', '-') * 2} Batch {batch_no} {T.sym('·', '-')} {len(files)} file(s) "
                  f"{T.sym('·', '-')} keys pressed or files dropped now are ignored ", w).ljust(w, T.sym('─', '-')),
            "gray")
    results, cancelled = [], False
    t0 = time.time()
    for i, f in enumerate(files, 1):
        try:
            results.append(convert(f, i, len(files), enc_label, enc_builder))
        except Cancelled:
            r = Result(f)
            r.status, r.msg = "cancel", "cancelled by user"
            results.append(r)
            cancelled = True
            break
        except KeyboardInterrupt:
            part = out_names(f)[1]
            if os.path.exists(part):
                os.remove(part)
            if T.live_lines:
                T.end_live([(f"   {T.sym('✘', 'X')} Cancelled", "red")])
            r = Result(f)
            r.status, r.msg = "cancel", "cancelled by user"
            results.append(r)
            cancelled = True
            break
        except Exception as e:  # never lose the summary because of one file
            r = Result(f)
            r.status, r.msg = "fail", f"{type(e).__name__}: {e}"
            results.append(r)
            T.end_live([(f"   {T.sym('✘', 'X')} {r.msg}", "red")])
    return report(results, time.time() - t0, cancelled, batch_no), cancelled


def main():
    global T
    T = Term()
    args = sys.argv[1:]
    fast = "--fast" in args
    pause = "--pause" in args
    unknown = [a for a in args if a.startswith("--") and a not in ("--fast", "--pause")]
    paths = [a for a in args if not a.startswith("--")]
    interactive = bool(sys.stdin) and sys.stdin.isatty() and (pause or not paths)
    if unknown:
        T.print(f"Unknown option(s): {' '.join(unknown)}", "red")
        T.print(__doc__)
        return 2
    if not FFMPEG or not FFPROBE:
        T.print("ffmpeg/ffprobe not found. Run the install-dependencies script for your OS (see README).", "red")
        if interactive:
            try:
                input("Press Enter to close...")
            except (EOFError, KeyboardInterrupt):
                pass
        return 2
    enc_label, enc_builder = pick_encoder(fast)
    header(enc_label)

    files = collect(paths) if paths else []
    if paths and not files:
        T.print("No video files found in what was given.", "red")
    if not files and not interactive:
        T.print(__doc__)
        return 1
    worst, batch_no = 0, 0
    while True:
        if not files:
            if not interactive:
                break
            files = ask_for_files()
            if files is None:
                break
        batch_no += 1
        bad, cancelled = run_batch(files, batch_no, enc_label, enc_builder)
        worst = max(worst, 130 if cancelled else (1 if bad else 0))
        files = []
        if not interactive:
            break
    return worst


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
