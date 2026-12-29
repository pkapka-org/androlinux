"""Touch, gesture, haptic and keyboard settings for the AndroLinux desktop.

One plain text file, /etc/androlinux/input.conf, read by the app whenever it changes.
People can share these files: `hoodfit input export` and `hoodfit input import`.

    sudo hoodfit input set gesture.swipe-right right-click
    sudo hoodfit input set haptic.right-click heavy
    sudo hoodfit input set gesture.three-finger-tap key:ctrl+alt+t

The app has its own copy of these rules (InputConfig.kt); the tests keep them in step.
"""
from __future__ import annotations

import os
import re
from pathlib import Path

from .config import HoodfitError

GESTURES = [
    "tap", "double-tap", "long-press",
    "swipe-left", "swipe-right", "swipe-up", "swipe-down",
    "two-finger-tap", "three-finger-tap",
]
HAPTIC_EVENTS = ["left-click", "right-click", "middle-click", "double-click", "drag",
                 "key", "keyboard", "shortcut", "bell"]
HAPTICS = ["none", "tick", "click", "double", "heavy"]
SIMPLE_ACTIONS = ["left-click", "right-click", "middle-click", "double-click", "drag", "keyboard", "none"]
MODIFIERS = ["ctrl", "alt", "shift", "super"]
NAMED_KEYS = (["enter", "esc", "tab", "space", "backspace", "delete", "insert", "home", "end",
               "pageup", "pagedown", "up", "down", "left", "right", "menu", "print"]
              + [f"f{i}" for i in range(1, 13)])

# (key, default value, help). The order here is the order in the file.
SETTINGS: list[tuple[str, str, str]] = [
    ("desktop.size", "auto", "auto = 600 pixels tall (Android's smallest tablet), as wide as the screen; or WIDTHxHEIGHT"),
    ("desktop.dpi", "96", "text and icon scale for Linux apps, 72-240"),
    ("mouse.mode", "touchpad", "touchpad = move the pointer like a laptop touchpad; direct = the pointer jumps to your finger"),
    ("mouse.speed", "1.5", "pointer speed in touchpad mode, 0.5-4"),
    ("keyboard.opacity", "0.45", "how solid the on-screen keyboard looks, 0.1-1 (lower = see more of the desktop)"),
    ("keyboard.height", "0.4", "keyboard height as a share of the screen, 0.25-0.6"),
    ("gesture.tap", "left-click", ""),
    ("gesture.double-tap", "double-click", ""),
    ("gesture.long-press", "drag", "drag = hold the left button down until you lift your finger"),
    ("gesture.swipe-right", "right-click", "a quick flick, not a slow drag"),
    ("gesture.swipe-left", "left-click", ""),
    ("gesture.swipe-up", "keyboard", "keyboard = show or hide the on-screen keyboard"),
    ("gesture.swipe-down", "none", ""),
    ("gesture.two-finger-tap", "right-click", ""),
    ("gesture.three-finger-tap", "key:alt+f1", "alt+f1 opens the applications menu"),
    ("haptic.left-click", "tick", ""),
    ("haptic.right-click", "double", "a different buzz, so you can feel which click happened"),
    ("haptic.middle-click", "click", ""),
    ("haptic.double-click", "click", ""),
    ("haptic.drag", "heavy", ""),
    ("haptic.key", "tick", "on-screen keyboard keys"),
    ("haptic.keyboard", "click", "keyboard shown or hidden"),
    ("haptic.shortcut", "click", "key: and run: gestures"),
    ("haptic.bell", "heavy", "when a Linux program rings the bell"),
]
DEFAULTS = {k: v for k, v, _ in SETTINGS}
HELP = {k: h for k, _, h in SETTINGS}

HEADER = """\
# AndroLinux touch, gesture, haptic and keyboard settings.
# Change them from the terminal:   sudo hoodfit input set KEY VALUE
# See every choice:                 hoodfit input help
# Share yours:                      hoodfit input export > my-input.conf
#                                   sudo hoodfit input import my-input.conf
# The app picks up changes by itself, within a couple of seconds.
"""


def conf_path() -> Path:
    return Path(os.environ.get("ANDROLINUX_INPUT_CONF", "/etc/androlinux/input.conf"))


def _number(value: str, lo: float, hi: float) -> bool:
    try:
        return lo <= float(value) <= hi
    except ValueError:
        return False


def valid_key_combo(combo: str) -> bool:
    parts = combo.lower().split("+")
    if not parts or any(not p for p in parts):
        return False
    *mods, key = parts
    if any(m not in MODIFIERS for m in mods) or len(set(mods)) != len(mods):
        return False
    return key in NAMED_KEYS or key in MODIFIERS or (len(key) == 1 and key.isprintable() and not key.isspace())


def check(key: str, value: str) -> str | None:
    """Return None if `key = value` is allowed, else a message saying what is allowed."""
    if key not in DEFAULTS:
        return f"unknown setting '{key}' (see: hoodfit input help)"
    if key == "desktop.size":
        m = re.fullmatch(r"(\d+)x(\d+)", value)
        if value == "auto" or (m and 640 <= int(m[1]) <= 3840 and 480 <= int(m[2]) <= 2160):
            return None
        return "desktop.size must be auto or WIDTHxHEIGHT (640x480 to 3840x2160)"
    if key == "desktop.dpi":
        return None if value.isdigit() and 72 <= int(value) <= 240 else "desktop.dpi must be 72-240"
    if key == "mouse.mode":
        return None if value in ("touchpad", "direct") else "mouse.mode must be touchpad or direct"
    if key == "mouse.speed":
        return None if _number(value, 0.5, 4) else "mouse.speed must be 0.5-4"
    if key == "keyboard.opacity":
        return None if _number(value, 0.1, 1) else "keyboard.opacity must be 0.1-1"
    if key == "keyboard.height":
        return None if _number(value, 0.25, 0.6) else "keyboard.height must be 0.25-0.6"
    if key.startswith("haptic."):
        return None if value in HAPTICS else f"{key} must be one of: {', '.join(HAPTICS)}"
    # gesture.*
    if value in SIMPLE_ACTIONS:
        return None
    if value.startswith("key:"):
        return None if valid_key_combo(value[4:]) else (
            f"'{value}' isn't a key combination: use e.g. key:ctrl+c, key:alt+f4, key:super, key:enter")
    if value.startswith("run:"):
        return None if value[4:].strip() else "run: needs a command, e.g. run:xfce4-terminal"
    return (f"{key} must be one of: {', '.join(SIMPLE_ACTIONS)}, "
            "key:COMBO (e.g. key:ctrl+c) or run:COMMAND (e.g. run:thonny)")


def parse(text: str, source: str = "input.conf") -> dict[str, str]:
    """Read `key = value` lines; '#' starts a comment. Raises HoodfitError on bad lines."""
    values: dict[str, str] = {}
    for n, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            raise HoodfitError(f"{source} line {n}: expected KEY = VALUE")
        key, value = (s.strip() for s in line.split("=", 1))
        if not value.startswith("run:"):
            value = value.split("#", 1)[0].strip()   # comments after values (not inside commands)
        problem = check(key, value)
        if problem:
            raise HoodfitError(f"{source} line {n}: {problem}")
        values[key] = value
    return values


def load() -> dict[str, str]:
    """Defaults, overridden by the settings file if it exists."""
    merged = dict(DEFAULTS)
    p = conf_path()
    if p.exists():
        merged.update(parse(p.read_text(), str(p)))
    return merged


def render(values: dict[str, str]) -> str:
    out = [HEADER]
    section = ""
    for key, _, help_text in SETTINGS:
        if key.split(".")[0] != section:
            section = key.split(".")[0]
            out.append("")
        if help_text:
            out.append(f"# {help_text}")
        out.append(f"{key} = {values[key]}")
    return "\n".join(out) + "\n"


def save(values: dict[str, str]) -> None:
    p = conf_path()
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        tmp = p.with_name(p.name + ".tmp")
        tmp.write_text(render(values))
        os.chmod(tmp, 0o644)
        os.replace(tmp, p)
    except PermissionError:
        raise HoodfitError(f"can't write {p}: run it with sudo")


def help_text() -> str:
    return f"""Settings (sudo hoodfit input set KEY VALUE):
{chr(10).join(f"  {k:<26} default {v:<13} {HELP[k]}" for k, v, _ in SETTINGS)}

Gestures can do: {', '.join(SIMPLE_ACTIONS)}
                 key:COMBO    press keys, e.g. key:ctrl+c  key:alt+tab  key:super  key:ctrl+alt+t
                 run:COMMAND  start a program in Linux, e.g. run:thonny  run:xfce4-terminal
  Modifiers: {', '.join(MODIFIERS)}.  Keys: a letter, digit or symbol, or {', '.join(NAMED_KEYS)}.
Haptics (the buzz you feel): {', '.join(HAPTICS)}.
Built in, not changeable: one-finger drag moves the pointer, two-finger drag scrolls,
pinch zooms the screen.
"""
