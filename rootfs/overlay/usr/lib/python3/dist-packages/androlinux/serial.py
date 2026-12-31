"""Serial devices plugged into the phone (USB-C) or paired over Bluetooth, as Linux serial ports.

    androlinux-phone serial list
    androlinux-phone serial open usb-1002          # -> /run/androlinux/tty/usb-1002
    screen /run/androlinux/tty/usb-1002 115200

`open` starts a small relay in the background. It owns a pseudo-terminal: programs open its
slave side like any serial port, and the relay passes bytes to and from the app, which talks to
the device. Line settings a program picks (baud, data bits, parity, stop bits) are sent to the
device, except data bits and parity: Linux's pseudo-terminals always report 8 bits, no parity,
so devices that need e.g. 8E1 or 7E1 are opened with --mode. Like a real Linux serial port, DTR and RTS go on when a program opens the port and off
when it closes it (that's what resets an Arduino for uploading). Programs that set DTR/RTS
themselves (esptool) can't do it on a pseudo-terminal: use `serial bootloader` / `serial reset`.
"""
from __future__ import annotations

import errno
import json
import os
import re
import select
import signal
import socket
import struct
import sys
import termios
import time

from . import phone

TTY_DIR = "/run/androlinux/tty"
DATA, CONTROL, END = b"D", b"C", b"E"
SPEEDS = {getattr(termios, n): int(n[1:]) for n in dir(termios) if n.startswith("B") and n[1:].isdigit()}
CMSPAR = getattr(termios, "CMSPAR", 0o10000000000)


def tty_dir() -> str:
    return os.environ.get("ANDROLINUX_TTY_DIR", TTY_DIR)


# --- framing (same as SerialRelay.kt) -------------------------------------------------

def frame(kind: bytes, payload: bytes) -> bytes:
    return kind + struct.pack(">I", len(payload)) + payload


class FrameReader:
    def __init__(self):
        self.buf = b""

    def feed(self, data: bytes):
        self.buf += data
        while len(self.buf) >= 5:
            n = struct.unpack(">I", self.buf[1:5])[0]
            if len(self.buf) < 5 + n:
                return
            kind, payload, self.buf = self.buf[:1], self.buf[5:5 + n], self.buf[5 + n:]
            yield kind, payload


# --- line settings ------------------------------------------------------------------

def params_of(attrs) -> dict:
    """Baud, data bits, parity and stop bits from termios attributes."""
    cflag = attrs[2]
    size = {termios.CS5: 5, termios.CS6: 6, termios.CS7: 7, termios.CS8: 8}.get(cflag & termios.CSIZE, 8)
    if not cflag & termios.PARENB:
        parity = "N"
    elif cflag & CMSPAR:
        parity = "M" if cflag & termios.PARODD else "S"
    else:
        parity = "O" if cflag & termios.PARODD else "E"
    return {"baud": SPEEDS.get(attrs[5], 115200), "data_bits": size, "parity": parity,
            "stop_bits": 2 if cflag & termios.CSTOPB else 1}


def parse_mode(mode: str) -> dict:
    """'8N1', '8E1', '7E2'... -> data bits, parity, stop bits."""
    m = re.fullmatch(r"([5-8])([NOEMSnoems])([12])", mode or "")
    if not m:
        raise phone.PhoneError(f"bad mode {mode!r}: use data bits, parity, stop bits, like 8N1 or 8E1", "bad_request")
    return {"data_bits": int(m.group(1)), "parity": m.group(2).upper(), "stop_bits": int(m.group(3))}


def describe(p: dict) -> str:
    return f"{p['baud']} {p['data_bits']}{p['parity']}{p['stop_bits']}"


# --- talking to the app ---------------------------------------------------------------

def connect(device_id: str) -> socket.socket:
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        s.connect(phone.socket_path())
    except (FileNotFoundError, ConnectionRefusedError):
        s.close()
        raise phone.PhoneError("can't reach the phone: this only works inside the AndroLinux app", "unavailable")
    s.sendall(json.dumps({"op": "serial_open", "id": device_id}).encode() + b"\n")
    s.settimeout(90)   # the phone may be showing a permission dialog
    line = b""
    while not line.endswith(b"\n"):
        c = s.recv(1)
        if not c:
            raise phone.PhoneError("the phone closed the connection", "protocol")
        line += c
    reply = json.loads(line)
    if not reply.get("ok"):
        s.close()
        raise phone.PhoneError(reply.get("error", "couldn't open the device"), reply.get("code", "error"))
    s.settimeout(None)
    return s


def devices() -> tuple[list[dict], str]:
    r = phone.call(op="serial_list")
    return r["devices"], r.get("bluetooth", "ok")


def control(device_id: str, dtr=None, rts=None, pulse_ms=None):
    req = {"op": "serial_control", "id": device_id}
    if dtr is not None:
        req["dtr"] = dtr
    if rts is not None:
        req["rts"] = rts
    if pulse_ms is not None:
        req["pulse_ms"] = pulse_ms
    phone.call(**req)


# --- the relay -----------------------------------------------------------------------

def make_pty(baud: int = 115200) -> tuple[int, str]:
    master, slave = os.openpty()
    path = os.ttyname(slave)
    attrs = termios.tcgetattr(slave)
    speed = next((k for k, v in SPEEDS.items() if v == baud), termios.B115200)
    attrs[4] = attrs[5] = speed
    termios.tcsetattr(slave, termios.TCSANOW, attrs)
    os.close(slave)   # programs open it by name; until then reads on the master say "hung up"
    os.set_blocking(master, False)
    return master, path


def relay(sock: socket.socket, master: int, hangup: bool = True, log=lambda msg: None, mode: dict | None = None) -> str:
    """Moves bytes until the device goes away or the relay is stopped. Returns why it ended."""
    frames = FrameReader()
    slave_open = False
    last_params = None
    pending = b""          # bytes for the program that the pty couldn't take yet
    next_check = 0.0

    def send(kind, payload):
        sock.sendall(frame(kind, payload))

    def current():
        return dict(params_of(termios.tcgetattr(master)), **(mode or {}))

    while True:
        now = time.monotonic()
        if now >= next_check:
            next_check = now + 0.1
            if not slave_open:
                try:
                    data = os.read(master, 65536)
                    slave_open = True
                except BlockingIOError:
                    data, slave_open = b"", True
                except OSError as e:
                    if e.errno != errno.EIO:
                        raise
                    data = b""
                if slave_open:
                    last_params = current()
                    send(CONTROL, json.dumps(dict(last_params, **({"dtr": True, "rts": True} if hangup else {}))).encode())
                    log(f"opened by a program ({describe(last_params)})")
                    if data:
                        send(DATA, data)
            else:
                p = current()
                if p != last_params:
                    last_params = p
                    send(CONTROL, json.dumps(p).encode())
                    log(f"settings changed to {describe(p)}")

        watch = [sock] + ([master] if slave_open else [])
        writable = [master] if (slave_open and pending) else []
        r, w, _ = select.select(watch, writable, [], 0.1)
        if master in w and pending:
            try:
                pending = pending[os.write(master, pending):]
            except BlockingIOError:
                pass
            except OSError:
                pending = b""
        if master in r:
            try:
                data = os.read(master, 65536)
                if data:
                    send(DATA, data)
            except BlockingIOError:
                pass
            except OSError as e:
                if e.errno != errno.EIO:
                    raise
                slave_open, pending = False, b""
                if hangup:
                    send(CONTROL, b'{"dtr":false,"rts":false}')
                log("closed by the program")
        if sock in r:
            chunk = sock.recv(65536)
            if not chunk:
                return "the phone closed the connection"
            for kind, payload in frames.feed(chunk):
                if kind == DATA and slave_open:
                    pending += payload
                    if len(pending) > 1 << 20:
                        pending = pending[-(1 << 20):]
                elif kind == END:
                    return json.loads(payload).get("reason", "the device went away")


# --- open / close / list ------------------------------------------------------------

def state_files(name: str) -> tuple[str, str, str]:
    d = tty_dir()
    return os.path.join(d, name), os.path.join(d, name + ".json"), os.path.join(d, name + ".log")


def opened() -> list[dict]:
    d = tty_dir()
    out = []
    if not os.path.isdir(d):
        return out
    for f in sorted(os.listdir(d)):
        if not f.endswith(".json"):
            continue
        try:
            with open(os.path.join(d, f)) as fh:
                info = json.load(fh)
            os.kill(info["pid"], 0)
            out.append(info)
        except (OSError, ValueError, KeyError):
            for p in state_files(f[:-5]):
                try:
                    os.unlink(p)
                except OSError:
                    pass
    return out


def open_port(device_id: str, name: str | None = None, hangup: bool = True, foreground: bool = False,
              mode: str | None = None) -> str:
    """Opens the device and makes its serial port; returns the port's path. Runs in the background unless foreground."""
    name = name or device_id
    fixed = parse_mode(mode) if mode else None
    if "/" in name or name.startswith("."):
        raise phone.PhoneError(f"bad port name: {name}", "bad_request")
    for info in opened():
        if info["name"] == name or info["id"] == device_id:
            raise phone.PhoneError(f"{device_id} is already open as {os.path.join(tty_dir(), info['name'])}", "busy")
    os.makedirs(tty_dir(), exist_ok=True)
    link, info_file, log_file = state_files(name)
    sock = connect(device_id)
    master, pts = make_pty()
    try:
        os.unlink(link)
    except FileNotFoundError:
        pass
    os.symlink(pts, link)

    def run():
        def log(msg):
            with open(log_file, "a") as f:
                f.write(time.strftime("%H:%M:%S ") + msg + "\n")
        signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
        with open(info_file, "w") as f:
            json.dump({"id": device_id, "name": name, "pid": os.getpid(), "pty": pts}, f)
        reason = "stopped"
        try:
            log(f"{device_id} ready at {link}")
            reason = relay(sock, master, hangup, log, fixed)
        finally:
            log(f"ended: {reason}")
            for p in (link, info_file):
                try:
                    os.unlink(p)
                except OSError:
                    pass
        return reason

    if foreground:
        return run()
    ready_r, ready_w = os.pipe()
    if os.fork() == 0:
        os.setsid()
        if os.fork() == 0:
            os.close(ready_r)
            null = os.open(os.devnull, os.O_RDWR)
            for fd in (0, 1, 2):
                os.dup2(null, fd)
            os.write(ready_w, b"1")
            os.close(ready_w)
            try:
                run()
            finally:
                os._exit(0)
        os._exit(0)
    os.close(ready_w)
    os.read(ready_r, 1)
    os.close(ready_r)
    sock.close()
    os.close(master)
    for _ in range(50):   # until the relay has written its state file
        if os.path.exists(info_file):
            break
        time.sleep(0.02)
    return link


def find_open(which: str) -> dict:
    for info in opened():
        if which in (info["name"], info["id"], os.path.join(tty_dir(), info["name"])):
            return info
    raise phone.PhoneError(f"{which} isn't open (see androlinux-phone serial list)", "not_open")


def close_port(which: str) -> None:
    info = find_open(which)
    os.kill(info["pid"], signal.SIGTERM)
    for _ in range(50):
        try:
            os.kill(info["pid"], 0)
            time.sleep(0.05)
        except OSError:
            return


def reset(which: str) -> None:
    """Arduino-style reset: DTR and RTS off for a moment, then on."""
    control(find_open(which)["id"], dtr=False, rts=False, pulse_ms=250)


def bootloader(which: str) -> None:
    """ESP32/ESP8266 download mode, the way esptool's classic reset does it."""
    dev = find_open(which)["id"]
    control(dev, dtr=False, rts=True)    # EN low: chip held in reset
    time.sleep(0.1)
    control(dev, dtr=True, rts=False)    # IO0 low, EN high: starts in the bootloader
    time.sleep(0.05)
    control(dev, dtr=False)
