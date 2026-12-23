"""Hardware plug-in manifests.

Manifests are flat `key: value` YAML files (a deliberately small subset, so
hoodfit needs nothing beyond the Python standard library). Community plug-ins
are shipped as apt packages that drop a manifest into /usr/share/hoodfit/plugins.
"""
from __future__ import annotations

from pathlib import Path

from .config import HoodfitError, plugin_dirs

TYPES = ("gpu", "cpu", "kernel", "storage")
CONNECTS = ("ssh", "jupyter")
NEEDS_KEY = ("ssh", "token", "none")

BUILTIN: dict[str, dict[str, str]] = {
    "builtin-gpu": {
        "name": "builtin-gpu",
        "type": "gpu",
        "connect": "ssh",
        "needs_key": "ssh",
        "description": "Any Linux machine with an NVIDIA GPU, reached over SSH",
        "check": "nvidia-smi --query-gpu=name,memory.total --format=csv,noheader",
        "workdir": "androlinux-jobs/{job}",
        "run": "{command}",
    },
    "builtin-cpu": {
        "name": "builtin-cpu",
        "type": "cpu",
        "connect": "ssh",
        "needs_key": "ssh",
        "description": "Any Linux machine reached over SSH",
        "check": "echo \"$(nproc) cores, $(uname -m), $(free -h | awk '/Mem:/{print $2}') RAM\"",
        "workdir": "androlinux-jobs/{job}",
        "run": "{command}",
    },
    "builtin-storage": {
        "name": "builtin-storage",
        "type": "storage",
        "connect": "ssh",
        "needs_key": "ssh",
        "description": "A folder on any machine reached over SSH",
        "check": "df -h . | tail -1",
        "workdir": "{path}",
        "run": "",
    },
    "builtin-kernel": {
        "name": "builtin-kernel",
        "type": "kernel",
        "connect": "jupyter",
        "needs_key": "token",
        "description": "A Jupyter server (remote notebook kernel)",
        "check": "",
        "workdir": "",
        "run": "",
    },
}


def parse_manifest(text: str, source: str = "<manifest>") -> dict[str, str]:
    data: dict[str, str] = {}
    for lineno, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if ":" not in line:
            raise HoodfitError(f"{source}:{lineno}: expected 'key: value'")
        key, _, value = line.partition(":")
        key, value = key.strip(), value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            quote, value = value[0], value[1:-1]
            if quote == '"':
                value = value.replace('\\"', '"').replace("\\\\", "\\")
        elif " #" in value:
            value = value.split(" #", 1)[0].rstrip()
        data[key] = value
    validate(data, source)
    return data


def validate(m: dict[str, str], source: str) -> None:
    for field in ("name", "type", "connect"):
        if not m.get(field):
            raise HoodfitError(f"{source}: missing '{field}'")
    if m["type"] not in TYPES:
        raise HoodfitError(f"{source}: type must be one of {', '.join(TYPES)}")
    if m["connect"] not in CONNECTS:
        raise HoodfitError(f"{source}: connect must be one of {', '.join(CONNECTS)}")
    m.setdefault("needs_key", "ssh" if m["connect"] == "ssh" else "token")
    if m["needs_key"] not in NEEDS_KEY:
        raise HoodfitError(f"{source}: needs_key must be one of {', '.join(NEEDS_KEY)}")
    m.setdefault("workdir", "androlinux-jobs/{job}")
    m.setdefault("run", "{command}")
    m.setdefault("check", "")
    m.setdefault("description", "")
    m.setdefault("token_env", "HOODFIT_TOKEN")


def load_all() -> dict[str, dict[str, str]]:
    found = dict(BUILTIN)
    for d in plugin_dirs():
        if not d.is_dir():
            continue
        for f in sorted(d.glob("*.yaml")) + sorted(d.glob("*.yml")):
            m = parse_manifest(f.read_text(), str(f))
            found[m["name"]] = m
    return found


def get(name: str) -> dict[str, str]:
    allp = load_all()
    if name not in allp:
        raise HoodfitError(f"no plug-in named '{name}'. Installed: {', '.join(sorted(allp))}")
    return allp[name]


def fill(template: str, **values: str) -> str:
    """Replace {key} placeholders without touching other braces (awk, shell)."""
    for k, v in values.items():
        template = template.replace("{" + k + "}", v)
    return template


def default_for(hw_type: str) -> str:
    return f"builtin-{hw_type}"


def manifest_path(name: str) -> Path | None:
    for d in plugin_dirs():
        for ext in ("yaml", "yml"):
            p = d / f"{name}.{ext}"
            if p.exists():
                return p
    return None
