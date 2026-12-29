"""Tests for build_rootfs.py using a small fake Debian base image."""
from __future__ import annotations

import hashlib
import io
import json
import os
import subprocess
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

import build_rootfs  # noqa: E402


def make_base(path: Path) -> None:
    """A tiny tarball shaped like a Debian rootfs, with things a real one has."""
    with tarfile.open(path, "w:xz") as t:
        def add(name, kind=tarfile.REGTYPE, data=b"", mode=0o644, uid=0, linkname="", dev=(0, 0)):
            info = tarfile.TarInfo(name)
            info.type, info.mode, info.uid, info.gid = kind, mode, uid, uid
            info.linkname = linkname
            info.devmajor, info.devminor = dev
            info.size = len(data) if kind == tarfile.REGTYPE else 0
            t.addfile(info, io.BytesIO(data) if kind == tarfile.REGTYPE else None)

        add("./", tarfile.DIRTYPE, mode=0o755)
        for d in ("./etc", "./usr", "./usr/bin", "./usr/local", "./usr/local/bin", "./var",
                  "./var/log", "./dev", "./root"):
            add(d, tarfile.DIRTYPE, mode=0o755)
        add("./etc/os-release", data=b'PRETTY_NAME="Debian GNU/Linux 13 (trixie)"\n')
        add("./etc/.pwd.lock", data=b"", mode=0o600)
        add("./etc/resolv.conf", tarfile.SYMTYPE, linkname="../run/systemd/resolve/stub-resolv.conf")
        add("./etc/hostname", data=b"debian\n")
        add("./usr/bin/apt", data=b"\x7fELF fake", mode=0o755)
        add("./var/log/apt.log", data=b"x", uid=100)
        add("./dev/null", tarfile.CHRTYPE, mode=0o666, dev=(1, 3))


class TestBuild(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix="rootfs-test-"))
        base = cls.tmp / "base.tar.xz"
        make_base(base)
        cls.manifest = build_rootfs.build(base, "arm64", cls.tmp / "dist", xz_preset=0)
        cls.out = cls.tmp / "dist" / "androlinux-rootfs-arm64.tar.xz"
        with tarfile.open(cls.out) as t:
            cls.members = {build_rootfs.norm(m.name): m for m in t.getmembers()}
            cls.read = {n: t.extractfile(m).read() for n, m in cls.members.items() if m.isfile()}

    def test_base_content_kept_with_owners_and_devices(self):
        self.assertIn(b"trixie", self.read["etc/os-release"])
        self.assertIn("etc/.pwd.lock", self.members)  # dot-files keep their names
        self.assertEqual(self.members["var/log/apt.log"].uid, 100)
        dev = self.members["dev/null"]
        self.assertTrue(dev.ischr())
        self.assertEqual((dev.devmajor, dev.devminor), (1, 3))
        self.assertEqual(self.members["usr/bin/apt"].mode & 0o777, 0o755)

    def test_overlay_replaces_base_files(self):
        resolv = self.members["etc/resolv.conf"]
        self.assertTrue(resolv.isfile(), "symlink should become a real file")
        self.assertIn(b"nameserver", self.read["etc/resolv.conf"])
        self.assertEqual(self.read["etc/hostname"], b"androlinux\n")
        names = [build_rootfs.norm(m) for m in self.members]
        self.assertEqual(len(names), len(set(names)), "no duplicate entries")

    def test_androlinux_pieces_present_and_executable(self):
        for path in ("usr/local/bin/hoodfit", "usr/local/bin/sudo", "usr/local/bin/androlinux-pack",
                     "usr/local/lib/androlinux/firstrun.sh"):
            self.assertEqual(self.members[path].mode & 0o777, 0o755, path)
            self.assertEqual(self.members[path].uid, 0)
        self.assertIn("usr/local/lib/hoodfit/hoodfit/cli.py", self.members)
        self.assertIn("usr/share/hoodfit/plugins/example-ssh-gpu.yaml", self.members)
        self.assertIn("etc/apt/apt.conf.d/99androlinux", self.members)
        self.assertTrue(self.members["run/androlinux"].isdir())
        self.assertFalse(any("__pycache__" in n for n in self.members))

    def test_manifest_and_checksum(self):
        digest = hashlib.sha256(self.out.read_bytes()).hexdigest()
        self.assertEqual(self.manifest["sha256"], digest)
        on_disk = json.loads((self.tmp / "dist" / "manifest.json").read_text())
        per_arch = json.loads((self.tmp / "dist" / "manifest-arm64.json").read_text())
        self.assertEqual(on_disk, per_arch)
        self.assertEqual(on_disk["size"], self.out.stat().st_size)
        sha_line = (self.tmp / "dist" / (self.out.name + ".sha256")).read_text()
        self.assertTrue(sha_line.startswith(digest))

    def test_hoodfit_runs_from_built_image(self):
        root = self.tmp / "extract"
        with tarfile.open(self.out) as t:
            for m in t.getmembers():
                if build_rootfs.norm(m.name).startswith("usr/local/"):
                    t.extract(m, root, filter="data")
        env = dict(os.environ, HOODFIT_LIB=str(root / "usr/local/lib/hoodfit"))
        out = subprocess.run([sys.executable, str(root / "usr/local/bin/hoodfit"), "--version"],
                             capture_output=True, text=True, env=env)
        self.assertEqual(out.stdout.strip(), "hoodfit 0.2.0", out.stderr)


class TestSudoShim(unittest.TestCase):
    SHIM = HERE.parent / "overlay" / "usr" / "local" / "bin" / "sudo"

    def run_shim(self, *args):
        return subprocess.run(["sh", str(self.SHIM), *args], capture_output=True, text=True)

    def test_runs_command(self):
        self.assertEqual(self.run_shim("echo", "hi").stdout, "hi\n")

    def test_ignores_common_flags(self):
        self.assertEqual(self.run_shim("-E", "-H", "echo", "ok").stdout, "ok\n")
        self.assertEqual(self.run_shim("-u", "root", "--", "echo", "x").stdout, "x\n")

    def test_passes_arguments_exactly(self):
        r = self.run_shim("printf", "[%s]", "a b", "-n")
        self.assertEqual(r.stdout, "[a b][-n]")


class TestPackScript(unittest.TestCase):
    def test_list_and_unknown(self):
        script = HERE.parent / "overlay" / "usr" / "local" / "bin" / "androlinux-pack"
        r = subprocess.run(["sh", str(script), "list"], capture_output=True, text=True)
        self.assertIn("notebooks", r.stdout)
        r = subprocess.run(["sh", str(script), "install", "toaster"], capture_output=True, text=True)
        self.assertEqual(r.returncode, 2)


if __name__ == "__main__":
    unittest.main()


class TestFetchListing(unittest.TestCase):
    """images.linuxcontainers.org URL-encodes the colon in build folder names."""

    def test_picks_newest_build_from_encoded_listing(self):
        html = ('<a href="20261213_05%3A24/">x</a>\n'
                '<a href="20261218_05%3A24/">x</a>\n'
                '<a href="20261217_05:24/">x</a>\n')
        seen = {}

        class Resp(io.BytesIO):
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

        def fake_urlopen(url, timeout=None):
            return Resp(html.encode())

        def fake_retrieve(url, dest):
            seen["url"] = url
            Path(dest).write_bytes(b"x")

        orig = build_rootfs.urllib.request.urlopen, build_rootfs.urllib.request.urlretrieve
        build_rootfs.urllib.request.urlopen = fake_urlopen
        build_rootfs.urllib.request.urlretrieve = fake_retrieve
        try:
            with tempfile.TemporaryDirectory() as d:
                build_rootfs.fetch("trixie", "arm64", Path(d) / "base.tar.xz")
        finally:
            build_rootfs.urllib.request.urlopen, build_rootfs.urllib.request.urlretrieve = orig
        self.assertTrue(seen["url"].endswith("/20261218_05%3A24/rootfs.tar.xz"), seen["url"])
