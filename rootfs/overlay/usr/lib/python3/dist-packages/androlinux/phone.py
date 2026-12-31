"""Use the phone from Linux: clipboard, notifications, opening links and files, sharing.

    from androlinux import phone
    phone.notify("Training finished", "accuracy 0.93")
    phone.clipboard_set("copied from Linux")
    print(phone.clipboard_get())
    phone.open("https://www.debian.org")
    phone.open("/root/report.pdf")          # opens in an Android app
    phone.share(path="/root/photo.png")     # Android's share sheet

Talks to the AndroLinux app over /run/androlinux/phone.sock (one JSON request and reply
per connection). Must stay in step with android/.../phone/PhoneProtocol.kt.
"""
from __future__ import annotations

import json
import os
import re
import socket

DEFAULT_SOCKET = "/run/androlinux/phone.sock"


class PhoneError(Exception):
    def __init__(self, message: str, code: str = "error"):
        super().__init__(message)
        self.code = code


def socket_path() -> str:
    return os.environ.get("ANDROLINUX_PHONE_SOCKET", DEFAULT_SOCKET)


def call(timeout: float = 15.0, **request) -> dict:
    path = socket_path()
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.settimeout(timeout)
            s.connect(path)
            s.sendall(json.dumps(request).encode() + b"\n")
            buf = b""
            while not buf.endswith(b"\n"):
                chunk = s.recv(65536)
                if not chunk:
                    break
                buf += chunk
    except (FileNotFoundError, ConnectionRefusedError):
        raise PhoneError("can't reach the phone: this only works inside the AndroLinux app", "unavailable")
    except socket.timeout:
        raise PhoneError("the phone didn't answer in time", "timeout")
    try:
        reply = json.loads(buf)
    except json.JSONDecodeError:
        raise PhoneError("the phone sent an invalid reply", "protocol")
    if not reply.get("ok"):
        raise PhoneError(reply.get("error", "phone error"), reply.get("code", "error"))
    return reply


def is_uri(target: str) -> bool:
    m = re.match(r"^([a-zA-Z][a-zA-Z0-9+.-]*):", target)
    return bool(m) and m.group(1).lower() not in ("file", "content")


def linux_path(path: str) -> str:
    """Absolute path with symlinks resolved, as the app expects."""
    if path.startswith("file://"):
        path = path[len("file://"):]
    return os.path.realpath(os.path.abspath(os.path.expanduser(path)))


def ping() -> dict:
    return call(op="ping")


def clipboard_get() -> str:
    return call(op="clipboard_get")["text"]


def clipboard_set(text: str) -> None:
    call(op="clipboard_set", text=text)


def notify(title: str, text: str = "", id: int | None = None) -> int:
    req = {"op": "notify", "title": title, "text": text}
    if id is not None:
        req["id"] = int(id)
    return call(**req)["id"]


def open(target: str) -> None:  # noqa: A001 (mirrors the command name)
    call(op="open", target=target if is_uri(target) else linux_path(target))


def share(text: str | None = None, path: str | None = None) -> None:
    if path is not None:
        call(op="share", path=linux_path(path))
    elif text is not None:
        call(op="share", text=text)
    else:
        raise PhoneError("share needs text or a file", "bad_request")
