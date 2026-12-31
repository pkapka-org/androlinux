"""hoodfit: plug-and-play virtual hardware for AndroLinux (BYOK)."""
from __future__ import annotations

import argparse
import datetime as dt
import getpass
import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

from . import __version__, input as inputconf, plugins, sync
from .config import HoodfitError, Registry
from .transport import SSH, Unreachable, generate_keypair, key_file, public_from_private
from .vault import Vault, VaultError

NAME_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,31}$")


def say(msg: str) -> None:
    print(f"hoodfit: {msg}", file=sys.stderr)


# ---------- helpers ----------

def ask_pin(vault: Vault) -> str | None:
    if not vault.pin_set():
        return None
    return os.environ.get("HOODFIT_PIN") or getpass.getpass("Vault PIN: ")


def ask_secret(prompt: str, token: str | None, from_stdin: bool) -> str:
    if token is not None:
        say("warning: a token typed in the command is saved in your shell history. "
            "Next time leave it out and hoodfit will ask for it.")
        secret = token
    elif from_stdin:
        secret = sys.stdin.read().rstrip("\n")
    else:
        secret = getpass.getpass(prompt)
    if not secret.strip():
        raise HoodfitError("empty token")
    return secret


def parse_ssh(text: str) -> tuple[str, int | None, str | None]:
    """USER@HOST[:PATH], or a connection line pasted from a provider's page such as
    'ssh -p 40022 root@1.2.3.4' or 'ssh -i key.pem ubuntu@host'. Returns (target, port, key file)."""
    words = shlex.split(text)
    if words and words[0] == "ssh":
        words = words[1:]
    target, port, key = None, None, None
    it = iter(words)
    for w in it:
        if w == "-p":
            port = int(next(it, "22"))
        elif w.startswith("-p") and w[2:].isdigit():
            port = int(w[2:])
        elif w == "-i":
            key = next(it, None)
        elif w in ("-o", "-l", "-J", "-L", "-R", "-D", "-F"):
            next(it, None)
        elif w.startswith("-"):
            continue
        elif target is None:
            target = w
    if not target:
        raise HoodfitError(f"no user@host in '{text}'")
    if target.startswith("ssh://"):
        rest = target[len("ssh://"):]
        hostpart, _, _ = rest.partition("/")
        if hostpart.count(":") == 1:
            hostpart, p = hostpart.split(":")
            port = int(p)
        target = hostpart
    return target, port, key


def ssh_for(hw: dict, key_path: str | None, timeout: int = 10) -> SSH:
    return SSH(hw["target"], hw.get("port", 22), key_path, connect_timeout=timeout)


def job_key(path: Path) -> str:
    base = re.sub(r"[^A-Za-z0-9_.-]", "_", path.name) or "job"
    return f"{base[:40]}-{hashlib.sha256(str(path).encode()).hexdigest()[:10]}"


def vault_or_none(entry: dict) -> Vault | None:
    return Vault() if entry.get("key") or entry.get("token") else None


def http_get(url: str, token: str | None, timeout: int = 8) -> dict:
    req = urllib.request.Request(url)
    if token:
        req.add_header("Authorization", f"token {token}")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read() or b"{}")


# ---------- keys ----------

def cmd_keys_set(a) -> int:
    vault = Vault()
    pin = ask_pin(vault)
    secret = ask_secret(f"Token for '{a.name}': ", a.token, a.stdin)
    vault.set(f"token:{a.name}", secret, pin)
    say(f"saved token '{a.name}' in the key vault")
    return 0


def cmd_keys_list(a) -> int:
    for n in Vault().list():
        print(n)
    return 0


def public_key_of(name: str, entry: dict) -> str:
    if entry.get("public_key"):
        return entry["public_key"]
    if not entry.get("key"):
        raise HoodfitError(f"'{name}' uses your own ~/.ssh keys, not a hoodfit key")
    return public_from_private(Vault().get(entry["key"]) or "")


def cmd_keys_show(a) -> int:
    print(public_key_of(a.name, Registry().get(a.name)))
    return 0


def cmd_keys_remove(a) -> int:
    vault = Vault()
    name = a.name if ":" in a.name else f"token:{a.name}"
    vault.remove(name, ask_pin(vault))
    say(f"removed '{name}'")
    return 0


# ---------- hardware ----------

def cmd_add(a) -> int:
    reg = Registry()
    items = reg.load()
    plugin = plugins.get(a.plugin or plugins.default_for(a.type))
    if plugin["type"] != a.type:
        raise HoodfitError(f"plug-in '{plugin['name']}' is for {plugin['type']}, not {a.type}")

    name = a.name or a.type
    if not NAME_RE.match(name):
        raise HoodfitError("name must be lowercase letters, digits, '-' or '_' (max 32)")
    if name in items:
        raise HoodfitError(f"'{name}' is already plugged in; use --name or 'hoodfit remove {name}'")

    entry: dict = {"type": a.type, "plugin": plugin["name"], "connect": plugin["connect"],
                   "added": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")}

    if plugin["connect"] == "ssh":
        if not a.ssh:
            raise HoodfitError(f"{a.type} needs --ssh user@host")
        target, port, key_from_line = parse_ssh(a.ssh)
        if port and a.port == 22:
            a.port = port
        if key_from_line and not a.key_file:
            a.key_file = key_from_line
        if a.type == "storage":
            host, sep, path = target.partition(":")
            target, entry["path"] = host, (path if sep and path else "androlinux-storage")
        entry.update(target=target, port=a.port)
    else:
        if not a.jupyter:
            raise HoodfitError("kernel needs --jupyter https://host:port")
        entry["url"] = a.jupyter.rstrip("/")

    if a.key_file and a.no_keygen:
        raise HoodfitError("use either --key-file or --no-keygen")
    imported = None
    if a.key_file:
        try:
            imported = Path(a.key_file).expanduser().read_text()
        except OSError as err:
            raise HoodfitError(f"can't read {a.key_file}: {err.strerror}")
        imported_public = public_from_private(imported)
    needs_vault = (plugin["needs_key"] == "ssh" and not a.no_keygen) or plugin["needs_key"] == "token"
    vault = Vault() if needs_vault else None
    pin = None
    if vault:
        pin = ask_pin(vault)
        vault.pin_check(pin)

    public_key = None
    if plugin["needs_key"] == "ssh" and imported is not None:
        vault.set(f"ssh:{name}", imported, pin)
        entry["key"] = f"ssh:{name}"
        entry["public_key"] = imported_public
    elif plugin["needs_key"] == "ssh" and not a.no_keygen:
        private, public_key = generate_keypair(f"androlinux-hoodfit-{name}")
        vault.set(f"ssh:{name}", private, pin)
        entry["key"] = f"ssh:{name}"
        entry["public_key"] = public_key
    if plugin["needs_key"] == "token":
        secret = ask_secret(f"Token for '{name}': ", a.token, a.token_stdin)
        vault.set(f"token:{name}", secret, pin)
        entry["token"] = f"token:{name}"
        entry["token_env"] = plugin.get("token_env", "HOODFIT_TOKEN")

    items[name] = entry
    reg.save(items)
    say(f"plugged in '{name}' ({a.type}, plug-in {plugin['name']})")
    if imported is not None:
        say(f"the key from {a.key_file} is now in the vault; you can delete that file: rm {shlex.quote(a.key_file)}")
        print(f"Check the connection with:  hoodfit test {name}")
    elif public_key:
        print("\nAdd this public key to the machine (your provider's SSH keys page, or its ~/.ssh/authorized_keys):\n")
        print(public_key + "\n")
        print(f"If the machine lets you log in with a password, hoodfit can add it for you:  hoodfit register {name}")
        print(f"Then check it with:  hoodfit test {name}   (show the key again: hoodfit keys show {name})")
    return 0


def cmd_register(a) -> int:
    """Puts the hoodfit public key into the machine's authorized_keys, logging in with a password
    (or your own ~/.ssh keys) once, the way ssh-copy-id does."""
    e = Registry().get(a.name)
    if e.get("connect") != "ssh":
        raise HoodfitError(f"'{a.name}' isn't an SSH machine")
    pub = public_key_of(a.name, e)
    q = shlex.quote(pub)
    script = ("umask 077; mkdir -p ~/.ssh && touch ~/.ssh/authorized_keys && "
              f"(grep -qxF {q} ~/.ssh/authorized_keys || echo {q} >> ~/.ssh/authorized_keys) && echo hoodfit-key-added")
    say(f"logging in to {e['target']} once to add the key (it may ask for the password)")
    proc = SSH(e["target"], e.get("port", 22), None).run(script, tty=True, capture=True)
    out = (proc.stdout or b"").decode(errors="replace")
    if "hoodfit-key-added" not in out:
        raise HoodfitError(f"couldn't add the key: {(proc.stderr or b'').decode(errors='replace').strip() or out.strip()}")
    with key_file(vault_or_none(e), e.get("key")) as kp:
        ok = ssh_for(e, kp).reachable()
    if not ok:
        raise HoodfitError("the key was added, but logging in with it still fails (does the server allow key logins?)")
    say(f"key registered: '{a.name}' now connects without a password")
    return 0


def cmd_remove(a) -> int:
    reg = Registry()
    items = reg.load()
    entry = reg.get(a.name)
    if entry.get("key") or entry.get("token"):
        vault = Vault()
        pin = ask_pin(vault)
        vault.pin_check(pin)
        for k in (entry.get("key"), entry.get("token")):
            if k:
                try:
                    vault.remove(k, pin)
                except VaultError as e:
                    if e.code != "not_found":
                        raise
    del items[a.name]
    reg.save(items)
    say(f"unplugged '{a.name}'")
    return 0


def probe(entry: dict) -> str:
    if entry["connect"] == "jupyter":
        try:
            http_get(entry["url"] + "/api", None, timeout=5)
            return "online"
        except (urllib.error.URLError, OSError, ValueError):
            return "offline"
    with key_file(vault_or_none(entry), entry.get("key")) as kp:
        return "online" if ssh_for(entry, kp, timeout=5).reachable() else "offline"


def cmd_status(a) -> int:
    items = Registry().load()
    rows = []
    for name, e in sorted(items.items()):
        where = e.get("url") or e["target"] + (f":{e['path']}" if e.get("path") else "")
        state = "not checked" if a.offline else probe(e)
        rows.append({"name": name, "type": e["type"], "where": where, "state": state})
    if a.json:
        print(json.dumps(rows, indent=2))
        return 0
    if not rows:
        print("Nothing plugged in. Everything runs on this phone.")
        print("Add hardware with: sudo hoodfit add gpu --ssh user@host")
        return 0
    print(f"{'NAME':<14}{'TYPE':<9}{'STATE':<13}WHERE")
    for r in rows:
        print(f"{r['name']:<14}{r['type']:<9}{r['state']:<13}{r['where']}")
    return 0


def cmd_test(a) -> int:
    e = Registry().get(a.name)
    plugin = plugins.get(e["plugin"])
    if e["connect"] == "jupyter":
        token = Vault().get(e["token"]) if e.get("token") else None
        try:
            info = http_get(e["url"] + "/api", None)
            specs = http_get(e["url"] + "/api/kernelspecs", token)
        except urllib.error.HTTPError as err:
            raise HoodfitError(f"Jupyter server answered {err.code}: check the token")
        except (urllib.error.URLError, OSError) as err:
            raise HoodfitError(f"cannot reach {e['url']}: {err}")
        kernels = ", ".join(sorted(specs.get("kernelspecs", {}))) or "none"
        print(f"OK: Jupyter {info.get('version', '?')}, kernels: {kernels}")
        return 0
    with key_file(vault_or_none(e), e.get("key")) as kp:
        ssh = ssh_for(e, kp)
        check = plugin.get("check") or "true"
        if e["type"] == "storage":
            check = f"mkdir -p {sync.remote_dir(e['path'])} && cd {sync.remote_dir(e['path'])} && {check}"
        proc = ssh.run(check, capture=True)
    out = proc.stdout.decode(errors="replace").strip()
    if proc.returncode != 0:
        err = proc.stderr.decode(errors="replace").strip()
        print(f"Connected, but the hardware check failed: {err or out or 'exit ' + str(proc.returncode)}")
        return 1
    print(f"OK: {out or 'connected'}")
    return 0


def run_local(command: list[str]) -> int:
    say("running on this phone")
    return subprocess.call(command)


def cmd_run(a) -> int:
    command = a.command[1:] if a.command[:1] == ["--"] else a.command
    if not command:
        raise HoodfitError("nothing to run: hoodfit run --on NAME -- your command")
    e = Registry().get(a.on)
    if e["type"] not in ("gpu", "cpu"):
        raise HoodfitError(f"'{a.on}' is {e['type']}; run works with gpu or cpu hardware")
    plugin = plugins.get(e["plugin"])
    root = Path.cwd()
    job = job_key(root)
    workdir = plugins.fill(plugin["workdir"], job=job)
    remote_cmd = plugins.fill(plugin["run"], command=shlex.join(command), workdir=workdir, job=job)

    vault = vault_or_none(e)
    token = vault.get(e["token"]) if vault and e.get("token") else None
    with key_file(vault, e.get("key")) as kp:
        ssh = ssh_for(e, kp)
        pats = sync.ignore_patterns(root)
        try:
            remote_before = sync.remote_manifest(ssh, workdir, pats) if not a.no_sync else {}
        except Unreachable as err:
            if a.fallback == "local":
                say(f"{err}")
                return run_local(command)
            raise
        local = sync.local_manifest(root) if not a.no_sync else {}
        sent = sync.push(ssh, root, workdir, sync.changed(local, remote_before))
        say(f"running on '{a.on}' ({e['target']}) · sent {sent} changed file(s)")

        full = f"mkdir -p {sync.remote_dir(workdir)} && cd {sync.remote_dir(workdir)} && {remote_cmd}"
        if token is not None:
            env = e.get("token_env", "HOODFIT_TOKEN")
            full = f"IFS= read -r {env} && export {env} && {full}"
            proc = ssh.run(full, input=token.encode() + b"\n", check_reachable=False)
        else:
            proc = ssh.run(full, stdin=subprocess.DEVNULL, check_reachable=False)
        rc = proc.returncode

        if not a.no_sync:
            remote_after = sync.remote_manifest(ssh, workdir, pats)
            got = sync.pull(ssh, root, workdir, sync.changed(remote_after, local))
            say(f"brought back {got} new or changed file(s)")
    if rc != 0:
        say(f"command exited with code {rc}")
    return rc


def cmd_shell(a) -> int:
    e = Registry().get(a.name)
    if e["connect"] != "ssh":
        raise HoodfitError(f"'{a.name}' is not an SSH machine")
    with key_file(vault_or_none(e), e.get("key")) as kp:
        return subprocess.call(ssh_for(e, kp).argv(tty=True))


def cmd_sync(a) -> int:
    e = Registry().get(a.name)
    if e["type"] != "storage":
        raise HoodfitError(f"'{a.name}' is {e['type']}; sync works with storage")
    root = Path(a.dir).resolve()
    root.mkdir(parents=True, exist_ok=True)
    with key_file(vault_or_none(e), e.get("key")) as kp:
        ssh = ssh_for(e, kp)
        pats = sync.ignore_patterns(root)
        remote = sync.remote_manifest(ssh, e["path"], pats)
        local = sync.local_manifest(root)
        if a.push:
            n = sync.push(ssh, root, e["path"], sync.changed(local, remote))
            say(f"sent {n} file(s) to '{a.name}'")
        else:
            n = sync.pull(ssh, root, e["path"], sync.changed(remote, local))
            say(f"got {n} file(s) from '{a.name}'")
    return 0


def cmd_plugins(a) -> int:
    for name, m in sorted(plugins.load_all().items()):
        print(f"{name:<28}{m['type']:<9}{m['description']}")
    return 0


# ---------- argument parsing ----------

# ---------- input (touch, gestures, haptics, keyboard) ----------

def cmd_input_show(a) -> int:
    values = dict(inputconf.DEFAULTS) if a.defaults else inputconf.load()
    for key, value in values.items():
        mark = "" if a.defaults or value == inputconf.DEFAULTS[key] else "   (changed)"
        print(f"{key:<26} {value}{mark}")
    return 0


def cmd_input_set(a) -> int:
    value = " ".join(a.value).strip()
    problem = inputconf.check(a.key, value)
    if problem:
        raise HoodfitError(problem)
    values = inputconf.load()
    values[a.key] = value
    inputconf.save(values)
    say(f"{a.key} = {value}")
    return 0


def cmd_input_reset(a) -> int:
    values = inputconf.load()
    if a.key:
        if a.key not in inputconf.DEFAULTS:
            raise HoodfitError(f"unknown setting '{a.key}' (see: hoodfit input help)")
        values[a.key] = inputconf.DEFAULTS[a.key]
    else:
        values = dict(inputconf.DEFAULTS)
    inputconf.save(values)
    say(f"{a.key or 'all settings'} back to default")
    return 0


def cmd_input_export(a) -> int:
    text = inputconf.render(inputconf.load())
    if a.file:
        Path(a.file).write_text(text)
        say(f"saved to {a.file}")
    else:
        sys.stdout.write(text)
    return 0


def cmd_input_import(a) -> int:
    src = Path(a.file)
    if not src.is_file():
        raise HoodfitError(f"no such file: {src}")
    incoming = inputconf.parse(src.read_text(), str(src))   # every line checked before anything is saved
    values = inputconf.load()
    values.update(incoming)
    inputconf.save(values)
    say(f"imported {len(incoming)} setting(s) from {src}")
    return 0


def cmd_input_help(a) -> int:
    sys.stdout.write(inputconf.help_text())
    return 0


def rewrite_keys_shortcut(argv: list[str]) -> list[str]:
    """Accept `hoodfit --keys "TOKEN" [--provider NAME]`, `--keys=TOKEN` and `-keys = TOKEN`."""
    for i, arg in enumerate(argv):
        if arg in ("--keys", "-keys") or arg.startswith(("--keys=", "-keys=")):
            rest = argv[:i] + argv[i + 1:]
            if "=" in arg and not arg.endswith("="):
                token = arg.split("=", 1)[1]
            else:
                j = i
                if j < len(rest) and rest[j] == "=":
                    rest.pop(j)
                if j >= len(rest):
                    raise HoodfitError("--keys needs a value")
                token = rest.pop(j)
            provider = "default"
            if "--provider" in rest:
                k = rest.index("--provider")
                provider = rest[k + 1] if k + 1 < len(rest) else provider
                del rest[k:k + 2]
            return ["keys", "set", provider, "--token", token] + rest
    return argv


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="hoodfit", description="Plug-and-play virtual hardware for AndroLinux.")
    p.add_argument("--version", action="version", version=f"hoodfit {__version__}")
    sub = p.add_subparsers(dest="cmd", required=True)

    keys = sub.add_parser("keys", help="manage tokens in the key vault")
    ks = keys.add_subparsers(dest="keys_cmd", required=True)
    s = ks.add_parser("set", help="save a token (you will be asked for it)")
    s.add_argument("name")
    g = s.add_mutually_exclusive_group()
    g.add_argument("--token", help="token value (discouraged: ends up in shell history)")
    g.add_argument("--stdin", action="store_true", help="read the token from standard input")
    s.set_defaults(fn=cmd_keys_set)
    ks.add_parser("list", help="list saved names (never values)").set_defaults(fn=cmd_keys_list)
    ksh = ks.add_parser("show", help="print the public SSH key of plugged-in hardware, to register it at a provider")
    ksh.add_argument("name")
    ksh.set_defaults(fn=cmd_keys_show)
    r = ks.add_parser("remove", help="delete a token")
    r.add_argument("name")
    r.set_defaults(fn=cmd_keys_remove)

    add = sub.add_parser("add", help="plug in hardware")
    add.add_argument("type", choices=plugins.TYPES)
    add.add_argument("--ssh", metavar="USER@HOST[:PATH]",
                     help="where to connect; a pasted line like 'ssh -p 40022 root@1.2.3.4' works too")
    add.add_argument("--jupyter", metavar="URL")
    add.add_argument("--port", type=int, default=22)
    add.add_argument("--name")
    add.add_argument("--plugin", help="community plug-in to use (see: hoodfit plugins)")
    add.add_argument("--no-keygen", action="store_true", help="use your own ~/.ssh keys instead")
    add.add_argument("--key-file", help="use a private key the provider gave you (a copy goes into the vault)")
    tg = add.add_mutually_exclusive_group()
    tg.add_argument("--token", help=argparse.SUPPRESS)
    tg.add_argument("--token-stdin", action="store_true", help="read the token from standard input")
    add.set_defaults(fn=cmd_add)

    reg_ = sub.add_parser("register", help="add hardware's public key to the machine, logging in once with a password")
    reg_.add_argument("name")
    reg_.set_defaults(fn=cmd_register)

    rm = sub.add_parser("remove", help="unplug hardware")
    rm.add_argument("name")
    rm.set_defaults(fn=cmd_remove)

    st = sub.add_parser("status", help="show plugged-in hardware")
    st.add_argument("--offline", action="store_true", help="don't check connections")
    st.add_argument("--json", action="store_true")
    st.set_defaults(fn=cmd_status)

    t = sub.add_parser("test", help="check a connection and its hardware")
    t.add_argument("name")
    t.set_defaults(fn=cmd_test)

    run = sub.add_parser("run", help="run a command on plugged-in hardware")
    run.add_argument("--on", required=True, metavar="NAME")
    run.add_argument("--fallback", choices=["none", "local"], default="none",
                     help="what to do if the hardware can't be reached")
    run.add_argument("--no-sync", action="store_true", help="don't send or bring back files")
    run.add_argument("command", nargs=argparse.REMAINDER)
    run.set_defaults(fn=cmd_run)

    sh = sub.add_parser("shell", help="open a terminal on plugged-in hardware")
    sh.add_argument("name")
    sh.set_defaults(fn=cmd_shell)

    sy = sub.add_parser("sync", help="send or fetch files with plugged-in storage")
    sy.add_argument("name")
    d = sy.add_mutually_exclusive_group(required=True)
    d.add_argument("--push", action="store_true")
    d.add_argument("--pull", action="store_true")
    sy.add_argument("--dir", default=".")
    sy.set_defaults(fn=cmd_sync)

    sub.add_parser("plugins", help="list installed plug-ins").set_defaults(fn=cmd_plugins)

    inp = sub.add_parser("input", help="touch, gestures, haptics and keyboard for the desktop")
    ins = inp.add_subparsers(dest="input_cmd", required=True)
    sh_ = ins.add_parser("show", help="show current settings")
    sh_.add_argument("--defaults", action="store_true", help="show the built-in defaults instead")
    sh_.set_defaults(fn=cmd_input_show)
    se = ins.add_parser("set", help="change a setting, e.g. set gesture.swipe-right right-click")
    se.add_argument("key")
    se.add_argument("value", nargs=argparse.REMAINDER)
    se.set_defaults(fn=cmd_input_set)
    rs = ins.add_parser("reset", help="put one setting, or all, back to default")
    rs.add_argument("key", nargs="?")
    rs.set_defaults(fn=cmd_input_reset)
    ex = ins.add_parser("export", help="print the settings file, to share it")
    ex.add_argument("file", nargs="?")
    ex.set_defaults(fn=cmd_input_export)
    im = ins.add_parser("import", help="load settings someone shared")
    im.add_argument("file")
    im.set_defaults(fn=cmd_input_import)
    ins.add_parser("help", help="list every setting and choice").set_defaults(fn=cmd_input_help)
    return p


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    try:
        args = build_parser().parse_args(rewrite_keys_shortcut(argv))
        return args.fn(args)
    except HoodfitError as e:
        say(f"error: {e}")
        return 2
    except KeyboardInterrupt:
        return 130
