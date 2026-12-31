"""End-to-end tests for hoodfit, using a fake SSH machine and the dev vault."""
from __future__ import annotations

import contextlib
import io
import json
import os
import stat
import sys
import tarfile
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from hoodfit import plugins, sync  # noqa: E402
from hoodfit.cli import main, rewrite_keys_shortcut  # noqa: E402
from hoodfit.config import HoodfitError  # noqa: E402
from hoodfit.devvault import DevVaultServer, VaultState  # noqa: E402
from hoodfit.vault import Vault, VaultError  # noqa: E402



class Env(unittest.TestCase):
    """Isolated hoodfit home, vault, fake remote machine and project folder."""

    pin: str | None = None

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="hoodfit-test-"))
        self.remote = self.tmp / "remote-home"
        self.project = self.tmp / "project"
        self.project.mkdir()
        self.log = self.tmp / "ssh.log"
        sock = str(self.tmp / "vault.sock")
        self.server = DevVaultServer(sock, VaultState(self.tmp / "vault.json", self.pin))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.env = mock.patch.dict(os.environ, {
            "HOODFIT_HOME": str(self.tmp / "etc"),
            "HOODFIT_STATE": str(self.tmp / "state"),
            "HOODFIT_PLUGIN_DIR": str(HERE.parent / "plugins"),
            "HOODFIT_VAULT_SOCKET": sock,
            "HOODFIT_SSH": f"{sys.executable} {HERE / 'fake_ssh.py'}",
            "FAKE_REMOTE_HOME": str(self.remote),
            "FAKE_SSH_LOG": str(self.log),
        })
        self.env.start()
        # HOODFIT_SSH holds an interpreter + script; make it a single executable.
        wrapper = self.tmp / "ssh"
        wrapper.write_text(f"#!/bin/sh\nexec {sys.executable} {HERE / 'fake_ssh.py'} \"$@\"\n")
        wrapper.chmod(0o755)
        os.environ["HOODFIT_SSH"] = str(wrapper)
        self.cwd = os.getcwd()
        os.chdir(self.project)

    def tearDown(self):
        os.chdir(self.cwd)
        self.env.stop()
        self.server.shutdown()
        self.server.server_close()

    def hoodfit(self, *argv: str, stdin: str = "") -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with mock.patch("sys.stdin", io.StringIO(stdin)), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            rc = main(list(argv))
        return rc, out.getvalue(), err.getvalue()

    def ssh_calls(self) -> list[dict]:
        if not self.log.exists():
            return []
        return [json.loads(line) for line in self.log.read_text().splitlines()]


class TestVault(Env):
    def test_set_get_list_remove(self):
        v = Vault()
        self.assertEqual(v.ping()["vault"], "devvault")
        v.set("token:kaggle", "s3cret")
        self.assertEqual(v.get("token:kaggle"), "s3cret")
        self.assertEqual(v.list(), ["token:kaggle"])
        v.remove("token:kaggle")
        self.assertIsNone(v.get("token:kaggle"))

    def test_store_file_is_private(self):
        Vault().set("token:x", "y")
        mode = stat.S_IMODE((self.tmp / "vault.json").stat().st_mode)
        self.assertEqual(mode, 0o600)

    def test_missing_vault_gives_clear_error(self):
        with self.assertRaises(VaultError) as cm:
            Vault(str(self.tmp / "nope.sock")).list()
        self.assertEqual(cm.exception.code, "unavailable")


class TestVaultPin(Env):
    pin = "4321"

    def test_changes_need_pin(self):
        v = Vault()
        self.assertTrue(v.pin_set())
        with self.assertRaises(VaultError) as cm:
            v.set("token:a", "b")
        self.assertEqual(cm.exception.code, "pin_required")
        with self.assertRaises(VaultError) as cm:
            v.set("token:a", "b", "0000")
        self.assertEqual(cm.exception.code, "bad_pin")
        v.set("token:a", "b", "4321")
        self.assertEqual(v.get("token:a"), "b")

    def test_lockout_after_wrong_pins(self):
        v = Vault()
        for _ in range(VaultState.MAX_FAILURES):
            with self.assertRaises(VaultError):
                v.pin_check("0000")
        with self.assertRaises(VaultError) as cm:
            v.pin_check("4321")
        self.assertEqual(cm.exception.code, "locked")

    def test_cli_uses_pin(self):
        rc, _, err = self.hoodfit("keys", "set", "kaggle", "--stdin", stdin="abc\n")
        self.assertEqual(rc, 2)  # no PIN given (getpass would prompt; env not set)
        with mock.patch.dict(os.environ, {"HOODFIT_PIN": "4321"}):
            rc, _, _ = self.hoodfit("keys", "set", "kaggle", "--stdin", stdin="abc\n")
        self.assertEqual(rc, 0)
        self.assertEqual(Vault().get("token:kaggle"), "abc")

    def setUp(self):
        super().setUp()
        # Without a terminal, getpass would hang; make it return nothing.
        p = mock.patch("getpass.getpass", return_value="")
        p.start()
        self.addCleanup(p.stop)


class TestKeysCommand(Env):
    def test_set_from_stdin_and_list(self):
        rc, _, _ = self.hoodfit("keys", "set", "kaggle", "--stdin", stdin="tok-123\n")
        self.assertEqual(rc, 0)
        rc, out, _ = self.hoodfit("keys", "list")
        self.assertEqual(out.strip(), "token:kaggle")
        self.assertNotIn("tok-123", out)

    def test_token_flag_warns_about_history(self):
        rc, _, err = self.hoodfit("keys", "set", "x", "--token", "t1")
        self.assertEqual(rc, 0)
        self.assertIn("shell history", err)

    def test_users_shortcut_syntax(self):
        # The style from the project discussion: sudo hoodfit -keys = "YOUR TOKENS HERE"
        rc, _, _ = self.hoodfit("-keys", "=", "YOUR TOKENS HERE")
        self.assertEqual(rc, 0)
        self.assertEqual(Vault().get("token:default"), "YOUR TOKENS HERE")
        rc, _, _ = self.hoodfit("--keys=abc", "--provider", "kaggle")
        self.assertEqual(Vault().get("token:kaggle"), "abc")

    def test_shortcut_rewrite(self):
        self.assertEqual(rewrite_keys_shortcut(["--keys", "T"]), ["keys", "set", "default", "--token", "T"])
        self.assertEqual(rewrite_keys_shortcut(["status"]), ["status"])


class TestHardware(Env):
    def add_cpu(self, name="cpu", target="user@box", keygen=False):
        args = ["add", "cpu", "--ssh", target, "--name", name]
        if not keygen:
            args.append("--no-keygen")
        rc, out, err = self.hoodfit(*args)
        self.assertEqual(rc, 0, err)
        return out

    def test_add_status_remove(self):
        self.add_cpu()
        rc, out, _ = self.hoodfit("status")
        self.assertIn("cpu", out)
        self.assertIn("online", out)
        rc, out, _ = self.hoodfit("status", "--json")
        self.assertEqual(json.loads(out)[0]["where"], "user@box")
        self.assertEqual(self.hoodfit("remove", "cpu")[0], 0)
        rc, out, _ = self.hoodfit("status")
        self.assertIn("Nothing plugged in", out)

    def test_duplicate_and_bad_names(self):
        self.add_cpu()
        self.assertEqual(self.hoodfit("add", "cpu", "--ssh", "a@b", "--no-keygen")[0], 2)
        self.assertEqual(self.hoodfit("add", "cpu", "--ssh", "a@b", "--name", "Bad Name", "--no-keygen")[0], 2)

    def test_offline_machine_shows_offline(self):
        self.add_cpu(target="user@unreachable")
        rc, out, _ = self.hoodfit("status")
        self.assertIn("offline", out)

    def test_hardware_check(self):
        self.add_cpu()
        rc, out, _ = self.hoodfit("test", "cpu")
        self.assertEqual(rc, 0)
        self.assertIn("cores", out)

    def test_keygen_stores_private_key_in_vault_only(self):
        keygen = self.tmp / "ssh-keygen"
        keygen.write_text(f"#!/bin/sh\nexec {sys.executable} {HERE / 'fake_keygen.py'} \"$@\"\n")
        keygen.chmod(0o755)
        os.environ["HOODFIT_SSH_KEYGEN"] = str(keygen)
        out = self.add_cpu(keygen=True)
        self.assertIn("ssh-ed25519", out)
        self.assertIn("PRIVATE KEY", Vault().get("ssh:cpu"))
        registry = (self.tmp / "etc" / "hardware.json").read_text()
        self.assertNotIn("PRIVATE KEY", registry)
        # Key is handed to ssh as a temp file during the call, then deleted.
        self.hoodfit("test", "cpu")
        call = self.ssh_calls()[-1]
        self.assertIn("-i", call["opts"])
        self.assertTrue(call["key_exists"])
        key_path = call["opts"][call["opts"].index("-i") + 1]
        self.assertFalse(os.path.exists(key_path))
        # Unplugging removes the key from the vault.
        self.hoodfit("remove", "cpu")
        self.assertIsNone(Vault().get("ssh:cpu"))

    def use_fake_keygen(self):
        keygen = self.tmp / "ssh-keygen"
        keygen.write_text(f"#!/bin/sh\nexec {sys.executable} {HERE / 'fake_keygen.py'} \"$@\"\n")
        keygen.chmod(0o755)
        os.environ["HOODFIT_SSH_KEYGEN"] = str(keygen)

    def test_pasted_connection_lines(self):
        from hoodfit.cli import parse_ssh
        self.assertEqual(parse_ssh("root@1.2.3.4"), ("root@1.2.3.4", None, None))
        self.assertEqual(parse_ssh("ssh -p 40022 root@1.2.3.4"), ("root@1.2.3.4", 40022, None))
        self.assertEqual(parse_ssh("ssh root@1.2.3.4 -p 40022"), ("root@1.2.3.4", 40022, None))
        self.assertEqual(parse_ssh("ssh -i ~/key.pem -o StrictHostKeyChecking=no ubuntu@gpu.example.net"),
                         ("ubuntu@gpu.example.net", None, "~/key.pem"))
        self.assertEqual(parse_ssh("ssh://user@host.example:2222"), ("user@host.example", 2222, None))
        self.assertEqual(parse_ssh("user@box:data/notes"), ("user@box:data/notes", None, None))
        with self.assertRaises(Exception):
            parse_ssh("ssh -p 22")
        # The parsed port is the one used.
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "ssh -p 40022 user@box", "--no-keygen")
        self.assertEqual(rc, 0, err)
        self.hoodfit("test", "cpu")
        opts = self.ssh_calls()[-1]["opts"]
        self.assertEqual(opts[opts.index("-p") + 1], "40022")

    def test_keys_show_and_register(self):
        self.use_fake_keygen()
        out = self.add_cpu(keygen=True)
        self.assertIn("hoodfit register cpu", out)
        rc, shown, _ = self.hoodfit("keys", "show", "cpu")
        self.assertEqual(shown.strip(), "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFakeKeyForTests androlinux-hoodfit-cpu")
        for _ in range(2):   # registering twice lists the key once
            rc, _, err = self.hoodfit("register", "cpu")
            self.assertEqual(rc, 0, err)
        keys = (self.remote / ".ssh" / "authorized_keys").read_text().splitlines()
        self.assertEqual(keys, [shown.strip()])
        # The login that adds the key uses a terminal (for a password) and no hoodfit key.
        add_call = [c for c in self.ssh_calls() if "authorized_keys" in c["command"]][0]
        self.assertIn("-t", add_call["opts"])
        self.assertNotIn("-i", add_call["opts"])

    def test_key_file_from_provider(self):
        self.use_fake_keygen()
        pem = self.tmp / "provider.pem"
        pem.write_text("-----BEGIN OPENSSH PRIVATE KEY-----\nNAME:provider\n-----END OPENSSH PRIVATE KEY-----\n")
        rc, out, err = self.hoodfit("add", "gpu", "--ssh", f"ssh -i {pem} -p 2200 ubuntu@box", "--name", "rented")
        self.assertEqual(rc, 0, err)
        self.assertIn("you can delete that file", err)
        self.assertNotIn("Add this public key", out)
        self.assertIn("NAME:provider", Vault().get("ssh:rented"))
        self.assertEqual(self.hoodfit("keys", "show", "rented")[1].strip(), "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFakeprovider provider")
        registry = (self.tmp / "etc" / "hardware.json").read_text()
        self.assertNotIn("PRIVATE KEY", registry)
        self.hoodfit("test", "rented")
        call = self.ssh_calls()[-1]
        self.assertTrue(call["key_exists"])
        self.assertEqual(call["opts"][call["opts"].index("-p") + 1], "2200")

    def test_key_file_problems(self):
        self.use_fake_keygen()
        locked = self.tmp / "locked"
        locked.write_text("-----BEGIN OPENSSH PRIVATE KEY-----\nENCRYPTED\n-----END OPENSSH PRIVATE KEY-----\n")
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "u@box", "--key-file", str(locked))
        self.assertEqual(rc, 2)
        self.assertIn("passphrase", err)
        notkey = self.tmp / "notes.txt"
        notkey.write_text("hello")
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "u@box", "--key-file", str(notkey))
        self.assertIn("not a usable SSH private key", err)
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "u@box", "--key-file", str(self.tmp / "missing"))
        self.assertIn("can't read", err)
        self.assertEqual(self.hoodfit("status", "--offline")[1].count("cpu"), 0)

    def test_plugins_listed(self):
        rc, out, _ = self.hoodfit("plugins")
        self.assertIn("builtin-gpu", out)
        self.assertIn("example-ssh-gpu", out)


class TestRun(Env):
    def setUp(self):
        super().setUp()
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "user@box", "--name", "big", "--no-keygen")
        self.assertEqual(rc, 0, err)
        (self.project / "data.txt").write_text("3\n4\n")
        (self.project / "sum.py").write_text(
            "nums = [int(x) for x in open('data.txt')]\n"
            "open('result.txt', 'w').write(str(sum(nums)))\n"
            "print('sum is', sum(nums))\n")
        (self.project / ".git").mkdir()
        (self.project / ".git" / "HEAD").write_text("ref: x")

    def test_run_sends_runs_and_brings_back(self):
        rc, _, err = self.hoodfit("run", "--on", "big", "--", "python3", "sum.py")
        self.assertEqual(rc, 0, err)
        self.assertIn("sent 2 changed file(s)", err)
        self.assertEqual((self.project / "result.txt").read_text(), "7")
        self.assertIn("brought back 1", err)
        # Ignored folders never leave the phone.
        jobs = list((self.remote / "androlinux-jobs").iterdir())
        self.assertEqual(len(jobs), 1)
        self.assertFalse((jobs[0] / ".git").exists())

    def test_second_run_sends_only_changes(self):
        self.hoodfit("run", "--on", "big", "--", "python3", "sum.py")
        rc, _, err = self.hoodfit("run", "--on", "big", "--", "python3", "sum.py")
        self.assertIn("sent 0 changed file(s)", err)
        (self.project / "data.txt").write_text("10\n")
        rc, _, err = self.hoodfit("run", "--on", "big", "--", "python3", "sum.py")
        self.assertIn("sent 1 changed file(s)", err)
        self.assertEqual((self.project / "result.txt").read_text(), "10")

    def test_no_sync_on_a_fresh_machine(self):
        rc, _, err = self.hoodfit("run", "--on", "big", "--no-sync", "--", "pwd")
        self.assertEqual(rc, 0, err)   # was "cd: ... No such file or directory"
        self.assertTrue((self.remote / "androlinux-jobs").is_dir())

    def test_exit_code_is_passed_through(self):
        rc, _, err = self.hoodfit("run", "--on", "big", "--", "sh", "-c", "exit 3")
        self.assertEqual(rc, 3)
        self.assertIn("exited with code 3", err)

    def test_arguments_with_spaces_and_quotes_survive(self):
        rc, _, _ = self.hoodfit("run", "--on", "big", "--", "sh", "-c", "printf '%s' \"$0\" > out.txt",
                                "it's a test")
        self.assertEqual(rc, 0)
        self.assertEqual((self.project / "out.txt").read_text(), "it's a test")

    def test_unreachable_fails_or_falls_back(self):
        self.hoodfit("add", "cpu", "--ssh", "user@unreachable", "--name", "down", "--no-keygen")
        rc, _, err = self.hoodfit("run", "--on", "down", "--", "true")
        self.assertEqual(rc, 2)
        self.assertIn("cannot reach", err)
        rc, _, err = self.hoodfit("run", "--on", "down", "--fallback", "local", "--",
                                  sys.executable, "sum.py")
        self.assertEqual(rc, 0)
        self.assertIn("running on this phone", err)
        self.assertEqual((self.project / "result.txt").read_text(), "7")

    def test_token_reaches_job_by_stdin_not_command_line(self):
        plugdir = self.tmp / "etc" / "plugins"
        plugdir.mkdir(parents=True)
        (plugdir / "tok-cpu.yaml").write_text(
            "name: tok-cpu\ntype: cpu\nconnect: ssh\nneeds_key: token\n"
            "token_env: MY_TOKEN\nrun: \"{command}\"\n")
        rc, _, err = self.hoodfit("add", "cpu", "--ssh", "user@box", "--name", "tk",
                                  "--plugin", "tok-cpu", "--token-stdin", stdin="sekret\n")
        self.assertEqual(rc, 0, err)
        rc, _, err = self.hoodfit("run", "--on", "tk", "--", "sh", "-c", "printf %s \"$MY_TOKEN\" > tok.txt")
        self.assertEqual(rc, 0, err)
        self.assertEqual((self.project / "tok.txt").read_text(), "sekret")
        self.assertFalse(any("sekret" in c["command"] for c in self.ssh_calls()))

    def test_run_rejects_storage(self):
        self.hoodfit("add", "storage", "--ssh", "user@box:files", "--name", "drive", "--no-keygen")
        rc, _, err = self.hoodfit("run", "--on", "drive", "--", "true")
        self.assertEqual(rc, 2)


class TestStorage(Env):
    def test_push_then_pull_elsewhere(self):
        self.hoodfit("add", "storage", "--ssh", "user@box:work/notes", "--name", "drive", "--no-keygen")
        (self.project / "essay.txt").write_text("my essay")
        (self.project / "sub").mkdir()
        (self.project / "sub" / "a.txt").write_text("a")
        rc, _, err = self.hoodfit("sync", "drive", "--push")
        self.assertEqual(rc, 0, err)
        self.assertEqual((self.remote / "work" / "notes" / "essay.txt").read_text(), "my essay")
        other = self.tmp / "other-phone"
        rc, _, err = self.hoodfit("sync", "drive", "--pull", "--dir", str(other))
        self.assertIn("got 2 file(s)", err)
        self.assertEqual((other / "sub" / "a.txt").read_text(), "a")


class TestSyncSafety(unittest.TestCase):
    def test_refuses_path_traversal_and_links(self):
        root = Path(tempfile.mkdtemp())
        for name, kind in (("../evil.txt", tarfile.REGTYPE), ("link", tarfile.SYMTYPE)):
            buf = io.BytesIO()
            with tarfile.open(fileobj=buf, mode="w") as t:
                info = tarfile.TarInfo(name)
                info.type = kind
                info.linkname = "/etc/passwd" if kind == tarfile.SYMTYPE else ""
                t.addfile(info, io.BytesIO(b"") if kind == tarfile.REGTYPE else None)
            buf.seek(0)
            with tarfile.open(fileobj=buf) as t, self.assertRaises(HoodfitError):
                sync.safe_extract(t, root)
        self.assertFalse((root.parent / "evil.txt").exists())

    def test_ignore_rules(self):
        pats = sync.DEFAULT_IGNORE + ["data/raw", "*.bin"]
        self.assertTrue(sync.ignored(".git/HEAD", pats))
        self.assertTrue(sync.ignored("a/__pycache__/x.pyc", pats))
        self.assertTrue(sync.ignored("data/raw/big.csv", pats))
        self.assertTrue(sync.ignored("model.bin", pats))
        self.assertFalse(sync.ignored("data/clean.csv", pats))

    def test_remote_dir_quoting(self):
        self.assertEqual(sync.remote_dir("~/my files"), "'my files'")
        with self.assertRaises(HoodfitError):
            sync.remote_dir("~")


class TestManifest(unittest.TestCase):
    def test_parse(self):
        m = plugins.parse_manifest(
            "# comment\nname: x\ntype: gpu\nconnect: ssh\n"
            "check: \"echo \\\"hi\\\"\"\nrun: '{command}'  \ndescription: plain text # note\n")
        self.assertEqual(m["check"], 'echo "hi"')
        self.assertEqual(m["run"], "{command}")
        self.assertEqual(m["description"], "plain text")
        self.assertEqual(m["needs_key"], "ssh")

    def test_invalid(self):
        with self.assertRaises(HoodfitError):
            plugins.parse_manifest("name: x\ntype: toaster\nconnect: ssh\n")
        with self.assertRaises(HoodfitError):
            plugins.parse_manifest("name x\n")

    def test_fill_leaves_other_braces(self):
        self.assertEqual(plugins.fill("awk '{print $2}' && {command}", command="ls"),
                         "awk '{print $2}' && ls")

    def test_shipped_example_is_valid(self):
        text = (HERE.parent / "plugins" / "example-ssh-gpu.yaml").read_text()
        self.assertEqual(plugins.parse_manifest(text)["type"], "gpu")


if __name__ == "__main__":
    unittest.main()
