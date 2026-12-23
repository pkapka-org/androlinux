#!/bin/sh
# Run the end-to-end setup test on a connected device or emulator.
#
#   sh scripts/run-device-test.sh path/to/androlinux-rootfs-<arch>.tar.xz [out-dir]
#
# Installs the debug app and test APKs (build them first with
# ./gradlew assembleDebug assembleDebugAndroidTest), wipes the app's data, pushes the
# Linux image, runs SetupOnDeviceTest, and saves logcat and screenshots to out-dir.
set -eu
IMAGE=${1:?usage: run-device-test.sh rootfs.tar.xz [out-dir]}
OUT=${2:-device-test-results}
ADB=${ADB:-adb}
PKG=org.androlinux.app
HERE=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$OUT"

$ADB wait-for-device
$ADB install -r -g "$HERE/app/build/outputs/apk/debug/app-debug.apk"
$ADB install -r -g "$HERE/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
$ADB shell pm clear $PKG >/dev/null
$ADB push "$IMAGE" /data/local/tmp/rootfs.tar.xz
$ADB logcat -c || true

set +e
$ADB shell am instrument -w -r \
  -e rootfsFile /data/local/tmp/rootfs.tar.xz \
  -e class $PKG.SetupOnDeviceTest \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrument.txt"
set -e

$ADB logcat -d -v time > "$OUT/logcat.txt" || true
grep "AndroLinuxTest" "$OUT/logcat.txt" > "$OUT/test-log.txt" || true
$ADB pull "/sdcard/Android/data/$PKG/files/screenshots" "$OUT/" >/dev/null 2>&1 || true
$ADB shell rm -f /data/local/tmp/rootfs.tar.xz || true

if grep -q "OK (1 test)" "$OUT/instrument.txt"; then
  echo "DEVICE TEST PASSED"
else
  echo "DEVICE TEST FAILED (see $OUT/)" >&2
  exit 1
fi
