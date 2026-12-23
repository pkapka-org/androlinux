"""Paths and the hardware registry (/etc/hoodfit/hardware.json)."""
from __future__ import annotations

import json
import os
import tempfile
from pathlib import Path


class HoodfitError(Exception):
    """An error shown to the user without a traceback."""


def home() -> Path:
    return Path(os.environ.get("HOODFIT_HOME", "/etc/hoodfit"))


def state_dir() -> Path:
    default = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "hoodfit"
    return Path(os.environ.get("HOODFIT_STATE", default))


def plugin_dirs() -> list[Path]:
    dirs = [home() / "plugins"]
    extra = os.environ.get("HOODFIT_PLUGIN_DIR", "/usr/share/hoodfit/plugins")
    dirs += [Path(p) for p in extra.split(os.pathsep) if p]
    return dirs


def write_private(path: Path, data: str) -> None:
    """Write a file atomically with 0600 permissions."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=".tmp-")
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(data)
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise


class Registry:
    """Plugged-in hardware, keyed by name."""

    def __init__(self, path: Path | None = None):
        self.path = path or home() / "hardware.json"

    def load(self) -> dict[str, dict]:
        if not self.path.exists():
            return {}
        try:
            return json.loads(self.path.read_text())
        except json.JSONDecodeError as e:
            raise HoodfitError(f"{self.path} is damaged: {e}") from e

    def save(self, items: dict[str, dict]) -> None:
        try:
            write_private(self.path, json.dumps(items, indent=2, sort_keys=True) + "\n")
        except PermissionError as e:
            raise HoodfitError(f"cannot write {self.path}: run with sudo") from e

    def get(self, name: str) -> dict:
        items = self.load()
        if name not in items:
            known = ", ".join(sorted(items)) or "none"
            raise HoodfitError(f"no hardware named '{name}' (plugged in: {known})")
        return items[name]
