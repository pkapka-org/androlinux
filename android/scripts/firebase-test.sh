#!/bin/sh
# Run the end-to-end setup test (SetupOnDeviceTest) on real phones in Firebase Test Lab.
#
#   FIREBASE_KEY=/path/to/service-account.json \
#   DEVICES="model=oriole,version=33 model=a52sxq,version=34" \
#   sh scripts/firebase-test.sh path/to/androlinux-rootfs-arm64.tar.xz
#
# Build first: ./gradlew assembleDebug assembleDebugAndroidTest (with proot in jniLibs).
# Needs the Google Cloud CLI (gcloud). The service account needs the roles
# "Firebase Test Lab Admin" and "Storage Admin" (Test Lab keeps results in a bucket),
# and the project needs the "Cloud Testing API" and "Cloud Tool Results API" enabled.
#
# Each device is one test run. Firebase's free plan allows 5 runs a day on real phones.
# List devices with:  gcloud firebase test android models list --filter=form=PHYSICAL
set -eu
IMAGE=${1:?usage: firebase-test.sh androlinux-rootfs-arm64.tar.xz}
: "${FIREBASE_KEY:?set FIREBASE_KEY to the service account JSON file}"
DEVICES=${DEVICES:-"model=oriole,version=33"}
HERE=$(cd "$(dirname "$0")/.." && pwd)
APP=$HERE/app/build/outputs/apk/debug/app-debug.apk
TEST=$HERE/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
[ -f "$APP" ] && [ -f "$TEST" ] || { echo "build the APKs first" >&2; exit 1; }
unzip -l "$APP" | grep -q "lib/arm64-v8a/libproot.so" || { echo "APK has no arm64 proot: run scripts/fetch-proot.sh aarch64" >&2; exit 1; }
command -v gcloud >/dev/null || { echo "gcloud not found: install the Google Cloud CLI" >&2; exit 1; }

PROJECT=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["project_id"])' "$FIREBASE_KEY")
# Keep gcloud's login separate from any other Google Cloud setup on this machine.
export CLOUDSDK_CONFIG=${CLOUDSDK_CONFIG:-$HOME/.config/androlinux-gcloud}
gcloud auth activate-service-account --key-file="$FIREBASE_KEY" --quiet
gcloud config set project "$PROJECT" --quiet

DEVICE_ARGS=""
for d in $DEVICES; do DEVICE_ARGS="$DEVICE_ARGS --device $d,locale=en,orientation=portrait"; done

# shellcheck disable=SC2086
gcloud firebase test android run \
  --type instrumentation \
  --app "$APP" \
  --test "$TEST" \
  $DEVICE_ARGS \
  --test-targets "class org.androlinux.app.SetupOnDeviceTest" \
  --other-files "/data/local/tmp/rootfs.tar.xz=$IMAGE" \
  --environment-variables "rootfsFile=/data/local/tmp/rootfs.tar.xz" \
  --directories-to-pull /sdcard/Android/data/org.androlinux.app/files/screenshots \
  --timeout 45m \
  --record-video \
  --quiet
