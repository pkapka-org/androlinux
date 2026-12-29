"""Tests for `hoodfit input` (desktop touch, gesture, haptic and keyboard settings)."""
from __future__ import annotations

import contextlib
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from hoodfit import cli, input as inputconf  # noqa: E402
from hoodfit.config import HoodfitError  # noqa: E402

SHIPPED = HERE.parent.parent / "rootfs" / "overlay" / "etc" / "androlinux" / "input.conf"


def run(*argv: str) -> tuple[int, str, str]:
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = cli.main(list(argv))
    return code, out.getvalue(), err.getvalue()


class TestInput(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.conf = self.tmp / "etc" / "androlinux" / "input.conf"
        p = mock.patch.dict(os.environ, {"ANDROLINUX_INPUT_CONF": str(self.conf)})
        p.start()
        self.addCleanup(p.stop)

    def test_defaults_without_a_file(self):
        self.assertEqual(inputconf.load(), inputconf.DEFAULTS)
        self.assertEqual(inputconf.DEFAULTS["gesture.swipe-right"], "right-click")
        self.assertEqual(inputconf.DEFAULTS["gesture.swipe-left"], "left-click")

    def test_set_and_show(self):
        self.assertEqual(run("input", "set", "gesture.swipe-right", "middle-click")[0], 0)
        code, out, _ = run("input", "show")
        self.assertIn("gesture.swipe-right        middle-click   (changed)", out)
        self.assertEqual(inputconf.load()["gesture.swipe-right"], "middle-click")

    def test_run_command_keeps_spaces_and_hashes(self):
        run("input", "set", "gesture.swipe-down", "run:echo", "a#b", "c")
        self.assertEqual(inputconf.load()["gesture.swipe-down"], "run:echo a#b c")

    def test_rejects_bad_values_and_keeps_file(self):
        run("input", "set", "haptic.key", "heavy")
        before = self.conf.read_text()
        for key, value in [("haptic.key", "buzz"), ("gesture.tap", "jump"), ("gesture.tap", "key:ctrl+"),
                           ("gesture.tap", "key:hyper+x"), ("gesture.tap", "key:ctrl+ctrl+c"),
                           ("desktop.size", "100x100"), ("keyboard.opacity", "2"), ("mouse.mode", "joystick"),
                           ("nope.key", "1"), ("gesture.tap", "run:  ")]:
            code, _, err = run("input", "set", key, value)
            self.assertEqual(code, 2, (key, value))
            self.assertIn("error", err)
        self.assertEqual(self.conf.read_text(), before)

    def test_key_combos(self):
        for ok in ["ctrl+c", "alt+f4", "super", "ctrl+alt+t", "shift+tab", "enter", "/", "ctrl+shift+Z"]:
            self.assertTrue(inputconf.valid_key_combo(ok), ok)
        for bad in ["", "+", "ctrl+", "hyper+x", "ab", "f13", "ctrl+ctrl+c"]:
            self.assertFalse(inputconf.valid_key_combo(bad), bad)

    def test_reset(self):
        run("input", "set", "mouse.mode", "direct")
        run("input", "set", "mouse.speed", "3")
        run("input", "reset", "mouse.mode")
        self.assertEqual(inputconf.load()["mouse.mode"], "touchpad")
        self.assertEqual(inputconf.load()["mouse.speed"], "3")
        run("input", "reset")
        self.assertEqual(inputconf.load(), inputconf.DEFAULTS)

    def test_export_import_round_trip(self):
        run("input", "set", "gesture.three-finger-tap", "run:thonny")
        shared = self.tmp / "shared.conf"
        run("input", "export", str(shared))
        run("input", "reset")
        code, _, err = run("input", "import", str(shared))
        self.assertEqual(code, 0, err)
        self.assertEqual(inputconf.load()["gesture.three-finger-tap"], "run:thonny")

    def test_import_is_all_or_nothing(self):
        bad = self.tmp / "bad.conf"
        bad.write_text("gesture.tap = right-click\ngesture.swipe-up = fly\n")
        code, _, err = run("input", "import", str(bad))
        self.assertEqual(code, 2)
        self.assertIn("line 2", err)
        self.assertFalse(self.conf.exists())

    def test_partial_file_keeps_other_defaults(self):
        self.conf.parent.mkdir(parents=True)
        self.conf.write_text("# mine\nmouse.mode = direct   # comment\n")
        self.assertEqual(inputconf.load()["mouse.mode"], "direct")
        self.assertEqual(inputconf.load()["gesture.tap"], "left-click")

    def test_unwritable_file_says_use_sudo(self):
        with mock.patch("os.replace", side_effect=PermissionError):
            code, _, err = run("input", "set", "mouse.mode", "direct")
        self.assertEqual(code, 2)
        self.assertIn("sudo", err)

    def test_shipped_file_matches_defaults(self):
        # rootfs/overlay/etc/androlinux/input.conf goes into the Linux image; the app's
        # Kotlin tests read the same file, which keeps both sides in step.
        self.assertEqual(SHIPPED.read_text(), inputconf.render(inputconf.DEFAULTS))
        with self.assertRaises(HoodfitError):
            inputconf.parse("gesture.tap\n")


if __name__ == "__main__":
    unittest.main()
