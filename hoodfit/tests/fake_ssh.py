#!/usr/bin/env python3
"""Stand-in for `ssh` in tests.

Runs the remote command with `sh -c` inside $FAKE_REMOTE_HOME. Host
'unreachable' behaves like a down machine (exit 255). Each call is logged to
$FAKE_SSH_LOG so tests can check the arguments (e.g. that -i was passed and
the key file existed at that moment).
"""
import json
import os
import subprocess
import sys

WITH_VALUE = {"-p", "-o", "-i", "-l", "-F", "-E"}

args = sys.argv[1:]
opts, i = [], 0
while i < len(args) and args[i].startswith("-"):
    if args[i] in WITH_VALUE:
        opts += args[i:i + 2]
        i += 2
    else:
        opts.append(args[i])
        i += 1
host = args[i] if i < len(args) else ""
command = " ".join(args[i + 1:])

key = opts[opts.index("-i") + 1] if "-i" in opts else None
log = os.environ.get("FAKE_SSH_LOG")
if log:
    with open(log, "a") as f:
        f.write(json.dumps({"host": host, "opts": opts, "command": command,
                            "key_exists": bool(key and os.path.exists(key))}) + "\n")

if host.endswith("unreachable"):
    sys.stderr.write("ssh: connect to host unreachable port 22: No route to host\n")
    sys.exit(255)

home = os.environ["FAKE_REMOTE_HOME"]
os.makedirs(home, exist_ok=True)
env = dict(os.environ, HOME=home)
sys.exit(subprocess.call(["sh", "-c", command or "sh"], cwd=home, env=env))
