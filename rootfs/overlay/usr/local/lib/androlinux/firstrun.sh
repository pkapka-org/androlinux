#!/bin/sh
# Runs once, the first time AndroLinux starts. Installs the base tools.
# The app shows this output in its setup screen.
set -eu
DONE=/var/lib/androlinux/firstrun.done
[ -f "$DONE" ] && exit 0
export DEBIAN_FRONTEND=noninteractive
echo "[androlinux] Updating package lists..."
apt-get update
echo "[androlinux] Installing base tools..."
apt-get install -y --no-install-recommends \
  python3 openssh-client ca-certificates tar coreutils findutils procps \
  less nano curl locales tzdata
mkdir -p /var/lib/androlinux
date -u +%Y-%m-%dT%H:%M:%SZ > "$DONE"
echo "[androlinux] Base system ready."
for pack in "$@"; do /usr/local/bin/androlinux-pack install "$pack"; done
