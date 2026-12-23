#!/bin/sh
# Run a command inside an unpacked AndroLinux ARM64 image on an x86 Linux desktop,
# with no root: Termux's proot (the same code the phone uses) plus qemu user emulation.
#
#   ROOTFS=work/arm64root PROOT=/path/to/termux-proot/src/proot \
#   PROOT_LOADER=/path/to/termux-proot/src/loader/loader QEMU=/path/to/qemu-aarch64 \
#   sh rootfs/run-on-desktop.sh /bin/sh /usr/local/lib/androlinux/firstrun.sh
#
# Unpack the image first:  tar -xJf androlinux-rootfs-arm64.tar.xz -C work/arm64root --exclude='./dev/*'
# Build proot from https://github.com/termux/proot (needs libtalloc-dev). Debian's
# packaged proot 5.1 is too old: it doesn't handle faccessat2, so apt install fails.
set -eu
: "${ROOTFS:?set ROOTFS to the unpacked image}" "${PROOT:?set PROOT}" "${PROOT_LOADER:?set PROOT_LOADER}" "${QEMU:?set QEMU}"
[ $# -gt 0 ] || set -- /bin/bash -l
exec env PROOT_NO_SECCOMP=1 PROOT_LOADER="$PROOT_LOADER" \
  "$PROOT" -q "$QEMU" -0 --link2symlink -r "$ROOTFS" \
  -b /dev -b /proc -b /sys -w /root \
  /usr/bin/env -i HOME=/root TERM="${TERM:-xterm}" LANG=C.UTF-8 \
  PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"
