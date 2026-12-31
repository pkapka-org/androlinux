"""androlinux-phone, its Python module and the Termux:API-style names, against a fake app."""
import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
OVERLAY = HERE.parent / "overlay"
BIN = OVERLAY / "usr" / "local" / "bin"
PYLIB = OVERLAY / "usr" / "lib" / "python3" / "dist-packages"


class FakeApp:
    """Answers like the app's PhoneProtocol and records each request."""

    def __init__(self, path):
        self.requests, self.clip = [], ""
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.bind(path)
        self.sock.listen(8)
        threading.Thread(target=self.serve, daemon=True).start()

    def serve(self):
        while True:
            try:
                conn, _ = self.sock.accept()
            except OSError:
                return
            with conn:
                buf = b""
                while not buf.endswith(b"\n"):
                    chunk = conn.recv(65536)
                    if not chunk:
                        break
                    buf += chunk
                req = json.loads(buf)
                self.requests.append(req)
                conn.sendall(json.dumps(self.answer(req)).encode() + b"\n")

    def answer(self, req):
        op = req.get("op")
        if op == "ping":
            return {"ok": True, "version": 1, "features": ["clipboard", "notify", "open", "share"]}
        if op == "clipboard_get":
            return {"ok": True, "text": self.clip}
        if op == "clipboard_set":
            self.clip = req["text"]
            return {"ok": True}
        if op == "notify":
            return {"ok": True, "id": req.get("id", 1000)}
        if op in ("open", "share"):
            if req.get("target", req.get("path", "")).endswith("missing.pdf"):
                return {"ok": False, "code": "not_found", "error": "no such file"}
            return {"ok": True}
        return {"ok": False, "code": "unknown_op", "error": "unknown"}

    def close(self):
        self.sock.close()


class PhoneTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.app = FakeApp(str(self.tmp / "phone.sock"))
        self.env = dict(os.environ, ANDROLINUX_PHONE_SOCKET=str(self.tmp / "phone.sock"),
                        PYTHONPATH=str(PYLIB), PATH=f"{BIN}:{os.environ['PATH']}", HOME=str(self.tmp))

    def tearDown(self):
        self.app.close()

    def run_cmd(self, *args, stdin=""):
        return subprocess.run(list(args), input=stdin, capture_output=True, text=True, env=self.env, timeout=30)

    def last(self):
        return self.app.requests[-1]

    def test_status(self):
        r = self.run_cmd("androlinux-phone", "status")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("clipboard, notify, open, share", r.stdout)

    def test_clipboard(self):
        self.run_cmd("androlinux-phone", "clipboard", "set", "hello", "world")
        self.assertEqual(self.run_cmd("androlinux-phone", "clipboard", "get").stdout, "hello world")
        self.run_cmd("androlinux-phone", "clipboard", "set", stdin="from\nstdin\n")
        self.assertEqual(self.app.clip, "from\nstdin\n")

    def test_notify(self):
        r = self.run_cmd("androlinux-phone", "notify", "Build done", "0", "errors", "--id", "5")
        self.assertEqual(r.stdout.strip(), "5")
        self.assertEqual(self.last(), {"op": "notify", "title": "Build done", "text": "0 errors", "id": 5})

    def test_open_link_and_file(self):
        self.run_cmd("androlinux-phone", "open", "https://www.debian.org")
        self.assertEqual(self.last(), {"op": "open", "target": "https://www.debian.org"})
        (self.tmp / "real.pdf").write_text("x")
        os.symlink(self.tmp / "real.pdf", self.tmp / "link.pdf")
        self.run_cmd("androlinux-phone", "open", str(self.tmp / "link.pdf"))
        self.assertEqual(self.last()["target"], str((self.tmp / "real.pdf").resolve()))   # symlink resolved
        r = self.run_cmd("androlinux-phone", "open", "~/missing.pdf")
        self.assertEqual(r.returncode, 1)
        self.assertIn("no such file", r.stderr)
        self.assertEqual(self.last()["target"], str(self.tmp.resolve() / "missing.pdf"))  # ~ expanded

    def test_share(self):
        self.run_cmd("androlinux-phone", "share", "look", "here")
        self.assertEqual(self.last(), {"op": "share", "text": "look here"})
        self.run_cmd("androlinux-phone", "share", "--file", str(self.tmp))
        self.assertEqual(self.last()["path"], str(self.tmp.resolve()))

    def test_termux_names(self):
        self.run_cmd("termux-clipboard-set", stdin="piped")
        self.assertEqual(self.run_cmd("termux-clipboard-get").stdout, "piped")
        self.run_cmd("termux-notification", "-t", "Hi", "-c", "there", "--id", "3", "--sound")
        self.assertEqual(self.last(), {"op": "notify", "title": "Hi", "text": "there", "id": 3})
        self.run_cmd("termux-open-url", "https://example.org")
        self.assertEqual(self.last(), {"op": "open", "target": "https://example.org"})
        self.run_cmd("termux-open", "--send", str(self.tmp))
        self.assertEqual(self.last()["op"], "share")
        self.run_cmd("termux-share", stdin="shared text")
        self.assertEqual(self.last(), {"op": "share", "text": "shared text"})

    def test_notify_send(self):
        r = self.run_cmd("notify-send", "-u", "critical", "-t", "5000", "Backup", "finished", "ok")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.last(), {"op": "notify", "title": "Backup", "text": "finished ok"})

    def test_outside_the_app(self):
        self.env["ANDROLINUX_PHONE_SOCKET"] = str(self.tmp / "nothing.sock")
        r = self.run_cmd("androlinux-phone", "status")
        self.assertEqual(r.returncode, 2)
        self.assertIn("only works inside the AndroLinux app", r.stderr)

    def test_module(self):
        sys.path.insert(0, str(PYLIB))
        os.environ["ANDROLINUX_PHONE_SOCKET"] = self.env["ANDROLINUX_PHONE_SOCKET"]
        try:
            from androlinux import phone
            self.assertEqual(phone.notify("t", "x"), 1000)
            phone.clipboard_set("m")
            self.assertEqual(phone.clipboard_get(), "m")
            with self.assertRaises(phone.PhoneError) as cm:
                phone.share()
            self.assertEqual(cm.exception.code, "bad_request")
        finally:
            sys.path.remove(str(PYLIB))
            del os.environ["ANDROLINUX_PHONE_SOCKET"]


if __name__ == "__main__":
    unittest.main()
