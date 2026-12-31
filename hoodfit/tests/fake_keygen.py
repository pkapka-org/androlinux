#!/usr/bin/env python3
"""Stand-in for ssh-keygen in tests:
  ssh-keygen -q -t ed25519 -N "" -C COMMENT -f PATH   makes a fake key pair
  ssh-keygen -y -P "" -f PATH                          prints the public key of a (fake) private key
"""
import sys

args = sys.argv[1:]
path = args[args.index("-f") + 1]
if "-y" in args:
    text = open(path).read()
    if "ENCRYPTED" in text:
        sys.exit("Load key \"%s\": incorrect passphrase supplied to decrypt private key" % path)
    if "BEGIN OPENSSH PRIVATE KEY" not in text:
        sys.exit("Load key \"%s\": invalid format" % path)
    name = text.split("NAME:")[1].split()[0] if "NAME:" in text else "generated"
    print(f"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFake{name} {name}")
    sys.exit(0)
comment = args[args.index("-C") + 1]
with open(path, "w") as f:
    f.write("-----BEGIN OPENSSH PRIVATE KEY-----\nZmFrZS1rZXk=\n-----END OPENSSH PRIVATE KEY-----\n")
with open(path + ".pub", "w") as f:
    f.write(f"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFakeKeyForTests {comment}\n")
