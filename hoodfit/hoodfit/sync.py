"""Send only changed files to a remote folder, and bring changed files back.

Uses sha256 hashes on both sides and tar over SSH, so the remote machine only
needs coreutils, find and tar (no rsync).
"""
from __future__ import annotations

import fnmatch
import hashlib
import os
import re
import shlex
import tarfile
import tempfile
from pathlib import Path

from .config import HoodfitError
from .transport import SSH

DEFAULT_IGNORE = [".git", "__pycache__", "*.pyc", ".hoodfit", ".ipynb_checkpoints", ".DS_Store"]


def ignore_patterns(root: Path) -> list[str]:
    pats = list(DEFAULT_IGNORE)
    f = root / ".hoodfitignore"
    if f.exists():
        pats += [ln.strip().rstrip("/") for ln in f.read_text().splitlines()
                 if ln.strip() and not ln.lstrip().startswith("#")]
    return pats


def ignored(rel: str, patterns: list[str]) -> bool:
    parts = rel.split("/")
    for pat in patterns:
        if "/" in pat:
            if fnmatch.fnmatch(rel, pat) or rel.startswith(pat + "/"):
                return True
        elif any(fnmatch.fnmatch(p, pat) for p in parts):
            return True
    return False


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def local_manifest(root: Path) -> dict[str, str]:
    pats = ignore_patterns(root)
    out: dict[str, str] = {}
    for dirpath, dirnames, filenames in os.walk(root):
        rel_dir = os.path.relpath(dirpath, root)
        rel_dir = "" if rel_dir == "." else rel_dir + "/"
        dirnames[:] = [d for d in dirnames
                       if not ignored(rel_dir + d, pats) and not os.path.islink(os.path.join(dirpath, d))]
        for name in filenames:
            rel = rel_dir + name
            full = Path(dirpath, name)
            if full.is_symlink() or not full.is_file() or ignored(rel, pats):
                continue
            out[rel] = sha256_file(full)
    return out


def remote_dir(workdir: str) -> str:
    """Quote a remote folder for the shell. '~/x' becomes 'x' (relative to home)."""
    if workdir.startswith("~/"):
        workdir = workdir[2:]
    if not workdir or workdir in ("~", "."):
        raise HoodfitError("remote folder is empty")
    return shlex.quote(workdir)


_LINE = re.compile(r"^([0-9a-f]{64})  \./(.+)$")


def remote_manifest(ssh: SSH, workdir: str, patterns: list[str]) -> dict[str, str]:
    d = remote_dir(workdir)
    proc = ssh.run(f"mkdir -p {d} && cd {d} && find . -type f -exec sha256sum {{}} +", capture=True)
    if proc.returncode != 0:
        raise HoodfitError("could not list remote files: " + proc.stderr.decode(errors="replace").strip())
    out: dict[str, str] = {}
    for line in proc.stdout.decode(errors="replace").splitlines():
        m = _LINE.match(line)
        if m and not ignored(m.group(2), patterns):
            out[m.group(2)] = m.group(1)
    return out


def changed(src: dict[str, str], dst: dict[str, str]) -> list[str]:
    return sorted(f for f, h in src.items() if dst.get(f) != h)


def push(ssh: SSH, root: Path, workdir: str, files: list[str]) -> int:
    if not files:
        return 0
    d = remote_dir(workdir)
    with tempfile.TemporaryFile() as buf:
        with tarfile.open(fileobj=buf, mode="w") as tar:
            for rel in files:
                tar.add(root / rel, arcname=rel, recursive=False)
        buf.seek(0)
        proc = ssh.run(f"mkdir -p {d} && cd {d} && tar -xf -", stdin=buf, capture=True)
    if proc.returncode != 0:
        raise HoodfitError("upload failed: " + proc.stderr.decode(errors="replace").strip())
    return len(files)


def pull(ssh: SSH, root: Path, workdir: str, files: list[str]) -> int:
    if not files:
        return 0
    d = remote_dir(workdir)
    names = "\n".join(files).encode() + b"\n"
    with tempfile.TemporaryFile() as buf:
        proc = ssh.run(f"cd {d} && tar -cf - -T -", input=names, stdout=buf)
        if proc.returncode != 0:
            raise HoodfitError("download failed: " + (proc.stderr or b"").decode(errors="replace").strip())
        buf.seek(0)
        with tarfile.open(fileobj=buf, mode="r") as tar:
            safe_extract(tar, root)
    return len(files)


def safe_extract(tar: tarfile.TarFile, root: Path) -> None:
    """Extract regular files only, never outside root."""
    root = root.resolve()
    for member in tar.getmembers():
        target = (root / member.name).resolve()
        if root not in target.parents or not (member.isfile() or member.isdir()):
            raise HoodfitError(f"refusing unsafe file from remote: {member.name}")
    tar.extractall(root, filter="data")
