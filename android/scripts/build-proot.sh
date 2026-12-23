#!/bin/sh
# Build proot from source (termux/proot plus our patches in proot-patches/) for one
# Android ABI, replacing the prebuilt libproot.so and loaders from fetch-proot.sh.
#
#   sh scripts/fetch-proot.sh x86_64        # first: gets libtalloc.so and libandroid-shmem.so
#   ANDROID_NDK_HOME=/path/to/ndk sh scripts/build-proot.sh x86_64
#
# Needs: git, make, the Android NDK, patchelf, and talloc.h (Debian: libtalloc-dev,
# or set TALLOC_INCLUDE to a folder holding talloc.h).
#
# Why: Termux's proot doesn't emulate every syscall Android's app seccomp filter
# blocks. On x86_64, glibc's readlink(2) is blocked, which breaks realpath(3) and apt.
set -eu
ARCH=${1:?usage: build-proot.sh aarch64|x86_64}
PROOT_REPO=${PROOT_REPO:-https://github.com/termux/proot.git}
PROOT_REF=${PROOT_REF:-313522956f1b189a231ae26e06b345c323eb8f44}  # tested commit
API=24
case $ARCH in
  aarch64) ABI=arm64-v8a; TRIPLE=aarch64-linux-android ;;
  x86_64)  ABI=x86_64;    TRIPLE=x86_64-linux-android ;;
  *) echo "unknown arch $ARCH" >&2; exit 1 ;;
esac
: "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to the NDK folder}"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$HERE/../app/src/main/jniLibs/$ABI
TOOLS=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
CC="$TOOLS/$TRIPLE$API-clang"
TALLOC_INCLUDE=${TALLOC_INCLUDE:-/usr/include}
[ -f "$OUT/libtalloc.so" ] && [ -f "$OUT/libandroid-shmem.so" ] || { echo "run fetch-proot.sh $ARCH first" >&2; exit 1; }
[ -f "$TALLOC_INCLUDE/talloc.h" ] || { echo "talloc.h not found in $TALLOC_INCLUDE" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
git clone -q "$PROOT_REPO" "$WORK/proot"
git -C "$WORK/proot" checkout -q "$PROOT_REF"
for p in "$HERE"/proot-patches/*.patch; do
  [ -f "$p" ] || continue
  echo "applying $(basename "$p")"
  git -C "$WORK/proot" apply "$p"
done

# Link against the Termux libraries already in jniLibs (same names as in the APK).
LIBS=$WORK/libs
mkdir -p "$LIBS"
cp "$OUT/libtalloc.so" "$LIBS/libtalloc.so"
cp "$OUT/libandroid-shmem.so" "$LIBS/libandroid-shmem.so"
# Only talloc.h: adding all of /usr/include would mix the desktop's C library
# headers into the Android build.
INC=$WORK/include
mkdir -p "$INC"
cp "$TALLOC_INCLUDE/talloc.h" "$INC/"

make -C "$WORK/proot/src" -j"$(nproc)" \
  CC="$CC" LD="$CC" STRIP="$TOOLS/llvm-strip" OBJCOPY="$TOOLS/llvm-objcopy" OBJDUMP="$TOOLS/llvm-objdump" \
  CFLAGS="-I$INC -O2 -DARG_MAX=131072 -Wno-error=implicit-function-declaration -Wno-deprecated-declarations" \
  LDFLAGS="-L$LIBS -ltalloc -landroid-shmem -Wl,-z,max-page-size=16384" \
  proot

cp "$WORK/proot/src/proot" "$OUT/libproot.so"
cp "$WORK/proot/src/loader/loader" "$OUT/libproot-loader.so"
[ -f "$WORK/proot/src/loader/loader-m32" ] && cp "$WORK/proot/src/loader/loader-m32" "$OUT/libproot-loader32.so"
"$TOOLS/llvm-strip" "$OUT/libproot.so" "$OUT/libproot-loader.so"
# Android only unpacks files named lib*.so, so the APK holds libtalloc.so, not .so.2.
patchelf --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
echo "built proot $PROOT_REF for $ABI:"
patchelf --print-needed "$OUT/libproot.so"
ls -l "$OUT"
