#!/usr/bin/env python3
"""Stand-in for `ssh-keygen -q -t ed25519 -N "" -C COMMENT -f PATH` in tests."""
import sys

args = sys.argv[1:]
path = args[args.index("-f") + 1]
comment = args[args.index("-C") + 1]
with open(path, "w") as f:
    f.write("-----BEGIN OPENSSH PRIVATE KEY-----\nZmFrZS1rZXk=\n-----END OPENSSH PRIVATE KEY-----\n")
with open(path + ".pub", "w") as f:
    f.write(f"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFakeKeyForTests {comment}\n")
