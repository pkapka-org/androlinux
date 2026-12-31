#!/bin/sh
# Runs every test that works without an Android toolchain.
set -e
cd "$(dirname "$0")"
echo "== hoodfit =="; (cd hoodfit && python3 -m unittest discover -s tests)
echo "== rootfs ==";  (cd rootfs && python3 -m unittest discover -s tests)
echo "== shell scripts =="
for f in rootfs/overlay/usr/local/bin/sudo rootfs/overlay/usr/local/bin/androlinux-pack \
         rootfs/overlay/usr/local/bin/androlinux-desktop rootfs/overlay/usr/local/bin/termux-* rootfs/overlay/usr/local/bin/notify-send rootfs/overlay/usr/local/lib/androlinux/*.sh \
         rootfs/overlay/etc/profile.d/androlinux.sh android/scripts/*.sh; do sh -n "$f"; done && echo "syntax OK"
if [ -x android/gradlew ]; then echo "== android =="; (cd android && ./gradlew test); fi
