"""SSH transport and short-lived key files."""
from __future__ import annotations

import contextlib
import os
import shutil
import subprocess
import tempfile
from typing import Iterator

from .config import HoodfitError
from .vault import Vault


class Unreachable(HoodfitError):
    pass


def ssh_bin() -> str:
    return os.environ.get("HOODFIT_SSH", "ssh")


def keygen_bin() -> str:
    return os.environ.get("HOODFIT_SSH_KEYGEN", "ssh-keygen")


class SSH:
    def __init__(self, target: str, port: int = 22, key_path: str | None = None,
                 connect_timeout: int = 10):
        self.target = target
        self.port = port
        self.key_path = key_path
        self.connect_timeout = connect_timeout

    def argv(self, remote_cmd: str | None = None, tty: bool = False) -> list[str]:
        args = [
            ssh_bin(), "-p", str(self.port),
            "-o", f"ConnectTimeout={self.connect_timeout}",
            "-o", "StrictHostKeyChecking=accept-new",
            "-o", "ServerAliveInterval=15",
        ]
        if not tty:
            args += ["-o", "BatchMode=yes"]
        if self.key_path:
            args += ["-i", self.key_path, "-o", "IdentitiesOnly=yes"]
        args.append("-t" if tty else "-T")
        args.append(self.target)
        if remote_cmd is not None:
            args.append(remote_cmd)
        return args

    def run(self, remote_cmd: str, *, input: bytes | None = None, stdin=None, stdout=None,
            capture: bool = False, tty: bool = False, check_reachable: bool = True,
            ) -> subprocess.CompletedProcess:
        kwargs: dict = {}
        if capture:
            kwargs["stdout"] = subprocess.PIPE
            kwargs["stderr"] = subprocess.PIPE
        elif stdout is not None:
            kwargs["stdout"] = stdout
            kwargs["stderr"] = subprocess.PIPE
        if input is not None:
            kwargs["input"] = input
        elif stdin is not None:
            kwargs["stdin"] = stdin
        try:
            proc = subprocess.run(self.argv(remote_cmd, tty), **kwargs)
        except FileNotFoundError:
            raise HoodfitError(f"'{ssh_bin()}' not found: sudo apt install openssh-client")
        if check_reachable and proc.returncode == 255:
            err = (proc.stderr or b"").decode(errors="replace").strip()
            raise Unreachable(f"cannot reach {self.target}: {err or 'ssh failed'}")
        return proc

    def reachable(self) -> bool:
        try:
            return self.run("true", capture=True).returncode == 0
        except Unreachable:
            return False


@contextlib.contextmanager
def key_file(vault: Vault | None, key_name: str | None) -> Iterator[str | None]:
    """Fetch a private key from the vault into a 0600 file that is deleted afterwards.

    Without a vault key, yields None so ssh uses the user's own ~/.ssh setup.
    """
    if not key_name or vault is None:
        yield None
        return
    secret = vault.get(key_name)
    if secret is None:
        raise HoodfitError(f"key '{key_name}' is missing from the vault: run 'sudo hoodfit add' again")
    tmpdir = tempfile.mkdtemp(prefix="hoodfit-key-")
    path = os.path.join(tmpdir, "id")
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(secret if secret.endswith("\n") else secret + "\n")
        yield path
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def public_from_private(private: str) -> str:
    """The public key for a private key (also checks it's a usable, passphrase-free SSH key)."""
    tmpdir = tempfile.mkdtemp(prefix="hoodfit-pub-")
    try:
        path = os.path.join(tmpdir, "id")
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(private if private.endswith("\n") else private + "\n")
        try:
            proc = subprocess.run([keygen_bin(), "-y", "-P", "", "-f", path],
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL)
        except FileNotFoundError:
            raise HoodfitError("ssh-keygen not found: sudo apt install openssh-client")
        if proc.returncode != 0:
            err = proc.stderr.decode(errors="replace").strip()
            if "passphrase" in err.lower() or "incorrect" in err.lower():
                raise HoodfitError("this key has a passphrase. Make a copy without one first:\n"
                                   "  cp KEY /tmp/k && ssh-keygen -p -N '' -f /tmp/k   (then use /tmp/k, and delete it after)")
            raise HoodfitError(f"not a usable SSH private key ({err or 'ssh-keygen -y failed'})")
        return proc.stdout.decode().strip()
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def generate_keypair(comment: str) -> tuple[str, str]:
    """Return (private_key, public_key) for a new ed25519 key."""
    tmpdir = tempfile.mkdtemp(prefix="hoodfit-keygen-")
    try:
        path = os.path.join(tmpdir, "id")
        try:
            subprocess.run([keygen_bin(), "-q", "-t", "ed25519", "-N", "", "-C", comment, "-f", path],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        except FileNotFoundError:
            raise HoodfitError("ssh-keygen not found: sudo apt install openssh-client")
        except subprocess.CalledProcessError as e:
            raise HoodfitError(f"ssh-keygen failed: {e.stderr.decode(errors='replace').strip()}")
        with open(path) as f:
            private = f.read()
        with open(path + ".pub") as f:
            public = f.read().strip()
        return private, public
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)
