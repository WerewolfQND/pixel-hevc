#!/usr/bin/env python3
"""Build the per-platform release archives from committed files (a tag or HEAD).

    python3 tools/build_release.py [ref]   # -> dist/pixel-hevc-<version>-{windows,macos,linux}.zip
                                           #    ref: tag or commit to build from (default HEAD)

Every archive contains a top folder pixel-hevc-<version>/ with:
  - the common files (core script, README, LICENSE, CHANGELOG, docs/);
  - the folder of its own platform.
.bat files get CRLF line endings; files that are executable in git keep the exec bit.
Then attach them to the release:
    gh release upload v<version> dist/*.zip --clobber
"""
import os, re, subprocess, sys, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
COMMON = ["pixel_hevc.py", "README.md", "LICENSE", "CHANGELOG.md", "docs/"]
PLATFORMS = {"windows": "windows/", "macos": "macos/", "linux": "linux/"}


def git(*args, binary=False):
    r = subprocess.run(["git", "-C", ROOT, *args], capture_output=True, check=True)
    return r.stdout if binary else r.stdout.decode("utf-8")


def tracked(ref, prefix):
    """(path, mode) of committed files under a path or folder."""
    out = []
    for line in git("ls-tree", "-r", ref, "--", prefix).splitlines():
        meta, path = line.split("\t", 1)
        out.append((path, meta.split()[0]))
    return out


def main():
    ref = sys.argv[1] if len(sys.argv) > 1 else "HEAD"
    if ref == "HEAD" and git("status", "--porcelain", "--untracked-files=no").strip():
        print("Warning: uncommitted changes are NOT included (archives are built from HEAD).")
    m = re.search(r'__version__\s*=\s*"([^"]+)"', git("show", f"{ref}:pixel_hevc.py"))
    if not m:
        sys.exit("__version__ not found in pixel_hevc.py")
    top = f"pixel-hevc-{m.group(1)}"
    stamp = tuple(int(x) for x in git("log", "-1", "--format=%cd",
                                      "--date=format:%Y %m %d %H %M %S", ref).split())
    dist = os.path.join(ROOT, "dist")
    os.makedirs(dist, exist_ok=True)

    for plat, folder in PLATFORMS.items():
        files = []
        for p in COMMON + [folder]:
            files += tracked(ref, p)
        name = os.path.join(dist, f"{top}-{plat}.zip")
        with zipfile.ZipFile(name, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
            for path, mode in sorted(files):
                data = git("show", f"{ref}:{path}", binary=True)
                if path.lower().endswith(".bat"):
                    data = data.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
                info = zipfile.ZipInfo(f"{top}/{path}", date_time=stamp)
                info.compress_type = zipfile.ZIP_DEFLATED
                info.create_system = 3  # unix, so unzip/Archive Utility honour the permission bits
                info.external_attr = (0o100000 | (0o755 if mode == "100755" else 0o644)) << 16
                z.writestr(info, data)
        print(f"dist/{os.path.basename(name)}  ({len(files)} files, {os.path.getsize(name)} bytes)")


if __name__ == "__main__":
    main()
