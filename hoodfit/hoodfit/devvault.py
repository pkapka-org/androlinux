"""Development key vault: same protocol as the AndroLinux app's vault.

FOR DEVELOPMENT AND TESTS ONLY. Secrets are stored in a 0600 JSON file, not
encrypted. On a phone the AndroLinux app provides the real, encrypted vault.

    python3 -m hoodfit.devvault --socket /tmp/vault.sock --store /tmp/vault.json [--pin 1234]
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import socketserver
import threading
import time
from pathlib import Path

from .config import write_private


def hash_pin(pin: str, salt: bytes | None = None) -> str:
    salt = salt or os.urandom(16)
    digest = hashlib.pbkdf2_hmac("sha256", pin.encode(), salt, 200_000)
    return salt.hex() + ":" + digest.hex()


def verify_pin(pin: str, stored: str) -> bool:
    salt_hex, digest_hex = stored.split(":")
    candidate = hash_pin(pin, bytes.fromhex(salt_hex)).split(":")[1]
    return hmac.compare_digest(candidate, digest_hex)


class VaultState:
    MAX_FAILURES = 5
    LOCKOUT_SECONDS = 30

    def __init__(self, store: Path, pin: str | None = None):
        self.store = store
        self.lock = threading.Lock()
        self.failures = 0
        self.locked_until = 0.0
        data = json.loads(store.read_text()) if store.exists() else {}
        self.secrets: dict[str, str] = data.get("secrets", {})
        self.pin_hash: str | None = data.get("pin_hash")
        if pin is not None:
            self.pin_hash = hash_pin(pin) if pin else None
            self._save()

    def _save(self) -> None:
        write_private(self.store, json.dumps({"secrets": self.secrets, "pin_hash": self.pin_hash}))

    def _check_pin(self, pin: str) -> dict | None:
        if not self.pin_hash:
            return None
        now = time.monotonic()
        if now < self.locked_until:
            return {"ok": False, "code": "locked", "error": "too many wrong PINs, try again later"}
        if pin and verify_pin(pin, self.pin_hash):
            self.failures = 0
            return None
        if pin:
            self.failures += 1
            if self.failures >= self.MAX_FAILURES:
                self.locked_until = now + self.LOCKOUT_SECONDS
                self.failures = 0
            return {"ok": False, "code": "bad_pin", "error": "wrong parent/teacher PIN"}
        return {"ok": False, "code": "pin_required", "error": "parent/teacher PIN required"}

    def handle(self, req: dict) -> dict:
        op = req.get("op")
        with self.lock:
            if op == "ping":
                return {"ok": True, "version": 1, "vault": "devvault"}
            if op == "status":
                return {"ok": True, "pin_set": bool(self.pin_hash)}
            if op == "list":
                return {"ok": True, "names": sorted(self.secrets)}
            if op == "get":
                name = req.get("name", "")
                if name not in self.secrets:
                    return {"ok": False, "code": "not_found", "error": f"no secret named {name}"}
                return {"ok": True, "secret": self.secrets[name]}
            if op in ("set", "remove", "pin_check"):
                denied = self._check_pin(req.get("pin", ""))
                if denied:
                    return denied
                if op == "pin_check":
                    return {"ok": True}
                name = req.get("name", "")
                if not name:
                    return {"ok": False, "code": "bad_request", "error": "name is required"}
                if op == "set":
                    secret = req.get("secret", "")
                    if not secret:
                        return {"ok": False, "code": "bad_request", "error": "secret is empty"}
                    self.secrets[name] = secret
                else:
                    if self.secrets.pop(name, None) is None:
                        return {"ok": False, "code": "not_found", "error": f"no secret named {name}"}
                self._save()
                return {"ok": True}
            return {"ok": False, "code": "bad_request", "error": f"unknown op {op!r}"}


class _Handler(socketserver.StreamRequestHandler):
    def handle(self) -> None:
        line = self.rfile.readline(1 << 20)
        try:
            reply = self.server.state.handle(json.loads(line))  # type: ignore[attr-defined]
        except (json.JSONDecodeError, AttributeError):
            reply = {"ok": False, "code": "protocol", "error": "invalid request"}
        self.wfile.write(json.dumps(reply).encode() + b"\n")


class DevVaultServer(socketserver.ThreadingUnixStreamServer):
    daemon_threads = True

    def __init__(self, socket_path: str, state: VaultState):
        if os.path.exists(socket_path):
            os.unlink(socket_path)
        Path(socket_path).parent.mkdir(parents=True, exist_ok=True)
        old = os.umask(0o177)  # socket usable only by this user
        try:
            super().__init__(socket_path, _Handler)
        finally:
            os.umask(old)
        self.state = state


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--socket", required=True)
    p.add_argument("--store", required=True)
    p.add_argument("--pin", help="set (or with '' clear) the parent/teacher PIN")
    a = p.parse_args()
    server = DevVaultServer(a.socket, VaultState(Path(a.store), a.pin))
    print(f"devvault listening on {a.socket} (development only, secrets not encrypted)")
    server.serve_forever()


if __name__ == "__main__":
    main()
