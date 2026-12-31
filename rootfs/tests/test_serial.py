"""Serial ports for Linux: the relay, real pseudo-terminals, and a fake app acting as the device."""
import json
import os
import socket
import struct
import subprocess
import sys
import tempfile
import termios
import threading
import time
import tty
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
OVERLAY = HERE.parent / "overlay"
BIN = OVERLAY / "usr" / "local" / "bin"
PYLIB = OVERLAY / "usr" / "lib" / "python3" / "dist-packages"
sys.path.insert(0, str(PYLIB))
from androlinux import serial as aserial  # noqa: E402


def frame(kind, payload):
    return kind + struct.pack(">I", len(payload)) + payload


class FakeApp:
    """Lists two devices; an opened device echoes data back, like the app's loopback test port."""

    def __init__(self, path):
        self.controls, self.requests = [], []
        self.streams = {}
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.bind(path)
        self.sock.listen(8)
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            try:
                conn, _ = self.sock.accept()
            except OSError:
                return
            threading.Thread(target=self.serve, args=(conn,), daemon=True).start()

    def serve(self, conn):
        line = b""
        while not line.endswith(b"\n"):
            line += conn.recv(1)
        req = json.loads(line)
        self.requests.append(req)
        op = req["op"]
        if op == "serial_list":
            conn.sendall(json.dumps({"ok": True, "bluetooth": "off", "devices": [
                {"id": "usb-7", "kind": "usb", "name": "QinHeng CH340", "detail": "1a86:7523 Ch34x", "open": False},
                {"id": "test-loopback", "kind": "test", "name": "Loopback", "detail": "debug", "open": False}]}).encode() + b"\n")
        elif op == "serial_control":
            self.controls.append({k: v for k, v in req.items() if k not in ("op",)})
            conn.sendall(b'{"ok":true}\n')
        elif op == "serial_open":
            if req["id"] == "usb-missing":
                conn.sendall(b'{"ok":false,"code":"not_found","error":"no USB serial device usb-missing"}\n')
                return
            conn.sendall(json.dumps({"ok": True, "id": req["id"]}).encode() + b"\n")
            self.streams[req["id"]] = conn
            buf = b""
            while True:
                chunk = conn.recv(65536)
                if not chunk:
                    return
                buf += chunk
                while len(buf) >= 5 and len(buf) >= 5 + struct.unpack(">I", buf[1:5])[0]:
                    n = struct.unpack(">I", buf[1:5])[0]
                    kind, payload, buf = buf[:1], buf[5:5 + n], buf[5 + n:]
                    if kind == b"D":
                        conn.sendall(frame(b"D", payload))
                    elif kind == b"C":
                        self.controls.append(json.loads(payload))

    def end(self, device_id, reason):
        self.streams[device_id].sendall(frame(b"E", json.dumps({"reason": reason}).encode()))

    def close(self):
        self.sock.close()


def wait(cond, seconds=5.0):
    end = time.time() + seconds
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.05)
    return cond()


class SerialTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.app = FakeApp(str(self.tmp / "phone.sock"))
        self.ttydir = self.tmp / "tty"
        os.environ["ANDROLINUX_PHONE_SOCKET"] = str(self.tmp / "phone.sock")
        os.environ["ANDROLINUX_TTY_DIR"] = str(self.ttydir)
        self.env = dict(os.environ, PYTHONPATH=str(PYLIB), PATH=f"{BIN}:{os.environ['PATH']}")

    def tearDown(self):
        for info in aserial.opened():
            try:
                aserial.close_port(info["name"])
            except Exception:
                pass
        self.app.close()
        del os.environ["ANDROLINUX_PHONE_SOCKET"], os.environ["ANDROLINUX_TTY_DIR"]

    def cli(self, *args):
        return subprocess.run(["androlinux-phone", "serial", *args], capture_output=True, text=True, env=self.env, timeout=30)

    def test_list(self):
        r = self.cli("list")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("usb-7", r.stdout)
        self.assertIn("QinHeng CH340 (1a86:7523 Ch34x)", r.stdout)
        self.assertIn("Bluetooth is off", r.stdout)

    def test_port_round_trip(self):
        r = self.cli("open", "usb-7", "--name", "arduino")
        self.assertEqual(r.returncode, 0, r.stderr)
        port = self.ttydir / "arduino"
        self.assertIn(f"Serial port ready: {port}", r.stdout)
        self.assertTrue(os.readlink(port).startswith("/dev/pts/"))
        self.assertIn("-> " + str(port), self.cli("list").stdout)

        # A program opens the port at 9600 baud, writes, and reads the device's answer.
        fd = os.open(port, os.O_RDWR | os.O_NOCTTY)
        tty.setraw(fd)
        attrs = termios.tcgetattr(fd)
        attrs[4] = attrs[5] = termios.B9600
        termios.tcsetattr(fd, termios.TCSANOW, attrs)
        self.assertTrue(wait(lambda: any(c.get("dtr") is True for c in self.app.controls)), self.app.controls)
        self.assertTrue(wait(lambda: any(c.get("baud") == 9600 for c in self.app.controls)), self.app.controls)
        os.write(fd, b"hello device\n")
        got = b""
        end = time.time() + 5
        while b"\n" not in got and time.time() < end:
            try:
                got += os.read(fd, 100)
            except BlockingIOError:
                time.sleep(0.05)
        self.assertEqual(got, b"hello device\n")
        os.close(fd)
        # Closing the port drops DTR/RTS, like a real serial port.
        self.assertTrue(wait(lambda: self.app.controls[-1] == {"dtr": False, "rts": False}), self.app.controls)

        self.assertEqual(self.cli("close", "arduino").returncode, 0)
        self.assertFalse(port.exists())
        self.assertEqual(aserial.opened(), [])

    def test_mode_for_parity(self):
        # Pseudo-terminals always say 8N1, so parity comes from --mode; the baud still follows the program.
        self.assertEqual(self.cli("open", "usb-7", "--mode", "8E1").returncode, 0)
        fd = os.open(self.ttydir / "usb-7", os.O_RDWR | os.O_NOCTTY)
        attrs = termios.tcgetattr(fd)
        attrs[4] = attrs[5] = termios.B19200
        termios.tcsetattr(fd, termios.TCSANOW, attrs)
        self.assertTrue(wait(lambda: any(c.get("baud") == 19200 and c.get("parity") == "E" and c.get("data_bits") == 8
                                         for c in self.app.controls)), self.app.controls)
        os.close(fd)
        self.assertIn("bad mode", self.cli("open", "usb-7", "--name", "x", "--mode", "9Q1").stderr)

    def test_no_hangup(self):
        self.cli("open", "usb-7", "--no-hangup")
        fd = os.open(self.ttydir / "usb-7", os.O_RDWR | os.O_NOCTTY)
        self.assertTrue(wait(lambda: len(self.app.controls) > 0))
        os.close(fd)
        time.sleep(0.4)
        self.assertFalse(any("dtr" in c for c in self.app.controls), self.app.controls)

    def test_open_picks_the_only_real_device(self):
        r = self.cli("open")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue((self.ttydir / "usb-7").is_symlink())
        r = self.cli("open", "usb-7")
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("already open", r.stderr)

    def test_device_errors(self):
        r = self.cli("open", "usb-missing")
        self.assertEqual(r.returncode, 1)
        self.assertIn("no USB serial device usb-missing", r.stderr)
        self.assertFalse((self.ttydir / "usb-missing").exists())
        self.assertIn("isn't open", self.cli("reset", "usb-9").stderr)

    def test_device_unplugged(self):
        self.cli("open", "usb-7")
        self.assertTrue(wait(lambda: "usb-7" in self.app.streams))
        self.app.end("usb-7", "the device went away (unplugged)")
        self.assertTrue(wait(lambda: not (self.ttydir / "usb-7").exists()))
        self.assertIn("the device went away", (self.ttydir / "usb-7.log").read_text())

    def test_reset_and_bootloader(self):
        self.cli("open", "usb-7", "--name", "esp")
        self.assertEqual(self.cli("reset", "esp").returncode, 0)
        self.assertEqual(self.app.controls[-1], {"id": "usb-7", "dtr": False, "rts": False, "pulse_ms": 250})
        self.app.controls.clear()
        self.assertEqual(self.cli("bootloader", "esp").returncode, 0)
        self.assertEqual(self.app.controls, [
            {"id": "usb-7", "dtr": False, "rts": True},
            {"id": "usb-7", "dtr": True, "rts": False},
            {"id": "usb-7", "dtr": False}])

    def test_params_of(self):
        attrs = [0, 0, termios.CS8, 0, termios.B115200, termios.B115200, []]
        self.assertEqual(aserial.params_of(attrs), {"baud": 115200, "data_bits": 8, "parity": "N", "stop_bits": 1})
        attrs[2] = termios.CS7 | termios.PARENB | termios.PARODD | termios.CSTOPB
        attrs[5] = termios.B9600
        self.assertEqual(aserial.params_of(attrs), {"baud": 9600, "data_bits": 7, "parity": "O", "stop_bits": 2})


if __name__ == "__main__":
    unittest.main()
