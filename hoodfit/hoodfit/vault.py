"""Client for the key vault.

On a phone the vault is the AndroLinux app itself: it stores secrets encrypted
with the Android Keystore and listens on a Unix socket inside the Linux world.
Off Android (development, tests) `hoodfit.devvault` speaks the same protocol.

Protocol: one JSON object per line in each direction.
  request  {"op": "ping"|"status"|"set"|"get"|"list"|"remove"|"pin_check",
            "name": str, "secret": str, "pin": str}
  response {"ok": true, ...} or {"ok": false, "code": str, "error": str}
"""
from __future__ import annotations

import json
import os
import socket

from .config import HoodfitError

DEFAULT_SOCKET = "/run/androlinux/vault.sock"
PROTOCOL_VERSION = 1


class VaultError(HoodfitError):
    def __init__(self, message: str, code: str = "error"):
        super().__init__(message)
        self.code = code


def socket_path() -> str:
    return os.environ.get("HOODFIT_VAULT_SOCKET", DEFAULT_SOCKET)


class Vault:
    def __init__(self, path: str | None = None, timeout: float = 10.0):
        self.path = path or socket_path()
        self.timeout = timeout

    def _call(self, **request) -> dict:
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.settimeout(self.timeout)
                s.connect(self.path)
                s.sendall(json.dumps(request).encode() + b"\n")
                buf = b""
                while not buf.endswith(b"\n"):
                    chunk = s.recv(65536)
                    if not chunk:
                        break
                    buf += chunk
        except (FileNotFoundError, ConnectionRefusedError):
            raise VaultError(
                f"key vault not running at {self.path}. "
                "Open the AndroLinux app, or start hoodfit.devvault for testing.",
                "unavailable",
            )
        except socket.timeout:
            raise VaultError("key vault did not answer in time", "timeout")
        try:
            reply = json.loads(buf)
        except json.JSONDecodeError:
            raise VaultError("key vault sent an invalid reply", "protocol")
        if not reply.get("ok"):
            raise VaultError(reply.get("error", "vault error"), reply.get("code", "error"))
        return reply

    def ping(self) -> dict:
        return self._call(op="ping", version=PROTOCOL_VERSION)

    def pin_set(self) -> bool:
        return bool(self._call(op="status").get("pin_set"))

    def pin_check(self, pin: str | None) -> None:
        self._call(op="pin_check", pin=pin or "")

    def set(self, name: str, secret: str, pin: str | None = None) -> None:
        self._call(op="set", name=name, secret=secret, pin=pin or "")

    def get(self, name: str) -> str | None:
        try:
            return self._call(op="get", name=name)["secret"]
        except VaultError as e:
            if e.code == "not_found":
                return None
            raise

    def list(self) -> list[str]:
        return list(self._call(op="list")["names"])

    def remove(self, name: str, pin: str | None = None) -> None:
        self._call(op="remove", name=name, pin=pin or "")
