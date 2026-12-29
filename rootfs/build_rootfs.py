#!/usr/bin/env python3
"""Build the AndroLinux root filesystem image.

Takes a Debian ARM64 base rootfs tarball and adds the AndroLinux pieces
(overlay/, hoodfit, plug-ins) by rewriting the archive stream. Nothing is
extracted, so it needs no root, no qemu and no ARM machine, and file owners,
permissions, symlinks and device entries from the base image are kept.

    # 1. Get a base image (Debian trixie arm64 from linuxcontainers.org):
    python3 build_rootfs.py fetch --arch arm64 --out base-arm64.tar.xz
    # 2. Build the AndroLinux image from it:
    python3 build_rootfs.py build --base base-arm64.tar.xz --arch arm64 --out dist/

Output: androlinux-rootfs-<arch>.tar.xz, plus .sha256, manifest.json and manifest-<arch>.json for
the app's first-run download.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import lzma
import os
import re
import sys
import tarfile
import time
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
OVERLAY = HERE / "overlay"
HOODFIT_PKG = REPO / "hoodfit" / "hoodfit"
HOODFIT_BIN = REPO / "hoodfit" / "bin" / "hoodfit"
HOODFIT_PLUGINS = REPO / "hoodfit" / "plugins"

LXC_INDEX = "https://images.linuxcontainers.org/images/debian/{release}/{arch}/default/"
VERSION = "0.2.0"


def overlay_files() -> dict[str, tuple[bytes | None, int]]:
    """Map of archive path -> (content or None for a directory, mode)."""
    files: dict[str, tuple[bytes | None, int]] = {}

    def add_tree(src: Path, dest: str, exec_all: bool = False) -> None:
        for p in sorted(src.rglob("*")):
            if "__pycache__" in p.parts or p.suffix == ".pyc":
                continue
            rel = f"{dest}/{p.relative_to(src).as_posix()}".lstrip("/")
            if p.is_dir():
                files[rel] = (None, 0o755)
            else:
                mode = 0o755 if exec_all or os.access(p, os.X_OK) else 0o644
                files[rel] = (p.read_bytes(), mode)

    add_tree(OVERLAY, "")
    add_tree(HOODFIT_PKG, "usr/local/lib/hoodfit/hoodfit")
    files["usr/local/bin/hoodfit"] = (HOODFIT_BIN.read_bytes(), 0o755)
    add_tree(HOODFIT_PLUGINS, "usr/share/hoodfit/plugins")
    # The vault socket folder lives in /run; keep the directory in the image.
    files["run/androlinux"] = (None, 0o755)
    files["etc/androlinux-release"] = (
        f"ANDROLINUX_VERSION={VERSION}\nBUILT={time.strftime('%Y-%m-%d', time.gmtime())}\n".encode(), 0o644)
    # Parent directories the overlay needs.
    for path in list(files):
        parts = path.split("/")
        for i in range(1, len(parts)):
            files.setdefault("/".join(parts[:i]), (None, 0o755))
    return files


def norm(name: str) -> str:
    while name.startswith("./"):
        name = name[2:]
    return "" if name == "." else name.strip("/")


def open_base(path: Path) -> tarfile.TarFile:
    return tarfile.open(path, mode="r:*")


def build(base: Path, arch: str, out_dir: Path, xz_preset: int = 6) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    out = out_dir / f"androlinux-rootfs-{arch}.tar.xz"
    files = overlay_files()
    now = int(time.time())
    replaced, kept, added = 0, 0, 0
    base_dirs: set[str] = set()

    with open_base(base) as src, lzma.open(out, "wb", preset=xz_preset) as raw, \
            tarfile.open(fileobj=raw, mode="w", format=tarfile.PAX_FORMAT) as dst:
        for m in src:
            name = norm(m.name)
            if not name:
                continue
            if name in files:
                content, _ = files[name]
                if content is None and m.isdir():
                    base_dirs.add(name)  # keep the base image's directory as is
                else:
                    replaced += 1
                    continue
            if m.isfile():
                dst.addfile(m, src.extractfile(m))
            else:
                dst.addfile(m)
            kept += 1

        for name in sorted(files):
            if name in base_dirs:
                continue
            content, mode = files[name]
            info = tarfile.TarInfo("./" + name)
            info.uid = info.gid = 0
            info.uname = info.gname = "root"
            info.mtime = now
            info.mode = mode
            if content is None:
                info.type = tarfile.DIRTYPE
                dst.addfile(info)
            else:
                info.size = len(content)
                dst.addfile(info, io.BytesIO(content))
            added += 1

    digest = hashlib.sha256(out.read_bytes()).hexdigest()
    (out_dir / (out.name + ".sha256")).write_text(f"{digest}  {out.name}\n")
    manifest = {
        "name": "androlinux-rootfs",
        "version": VERSION,
        "arch": arch,
        "file": out.name,
        "size": out.stat().st_size,
        "sha256": digest,
        "base": base.name,
        "entries": {"kept": kept, "replaced": replaced, "added": added},
    }
    text = json.dumps(manifest, indent=2) + "\n"
    (out_dir / "manifest.json").write_text(text)
    # The app asks for manifest-<arch>.json, so images for several architectures
    # can sit in one release folder.
    (out_dir / f"manifest-{arch}.json").write_text(text)
    return manifest


def fetch(release: str, arch: str, out: Path) -> Path:
    """Download the newest Debian base rootfs from images.linuxcontainers.org."""
    index_url = LXC_INDEX.format(release=release, arch=arch)
    with urllib.request.urlopen(index_url, timeout=30) as r:
        html = r.read().decode()
    # The server writes the colon either plain or URL-encoded (20261218_05%3A24).
    found = re.findall(r'href="(\d{8}_\d{2}(?::|%3A)\d{2})/"', html)
    builds = sorted({urllib.parse.unquote(b) for b in found})
    if not builds:
        sys.exit(f"no builds listed at {index_url}")
    url = f"{index_url}{urllib.parse.quote(builds[-1])}/rootfs.tar.xz"
    print(f"downloading {url}")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(out.suffix + ".part")
    urllib.request.urlretrieve(url, tmp)
    os.replace(tmp, out)
    print(f"saved {out} ({out.stat().st_size // (1 << 20)} MB)")
    return out


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    f = sub.add_parser("fetch")
    f.add_argument("--release", default="trixie")
    f.add_argument("--arch", default="arm64", choices=["arm64", "armhf", "amd64"])
    f.add_argument("--out", type=Path, required=True)
    b = sub.add_parser("build")
    b.add_argument("--base", type=Path, required=True)
    b.add_argument("--arch", default="arm64", choices=["arm64", "armhf", "amd64"])
    b.add_argument("--out", type=Path, default=HERE / "dist")
    b.add_argument("--xz-preset", type=int, default=6)
    a = p.parse_args()
    if a.cmd == "fetch":
        fetch(a.release, a.arch, a.out)
    else:
        print(json.dumps(build(a.base, a.arch, a.out, a.xz_preset), indent=2))


if __name__ == "__main__":
    main()
