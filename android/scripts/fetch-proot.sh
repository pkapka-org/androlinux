#!/bin/sh
# Put proot into the APK as native libraries (lib*.so), so Android lets the app run it.
#
# Takes Termux's maintained aarch64 builds of proot, libtalloc and libandroid-shmem, renames them
# to lib*.so, and patches proot to look for libtalloc.so (Android only unpacks
# files named lib*.so from an APK). Needs: curl, dpkg-deb or ar+tar, patchelf.
#
#   sh scripts/fetch-proot.sh            # all ABIs (aarch64 and x86_64)
#   sh scripts/fetch-proot.sh aarch64    # phones only
#
# proot is GPL-2.0: publish its source (or a link to the exact version) with the app.
set -eu
REPO=https://packages.termux.dev/apt/termux-main
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# Termux architecture -> Android ABI folder. Default: every ABI the app ships.
abi_dir() { case $1 in aarch64) echo arm64-v8a ;; x86_64) echo x86_64 ;; *) echo "unknown arch $1" >&2; exit 1 ;; esac; }
[ $# -gt 0 ] || set -- aarch64 x86_64

for ARCH in "$@"; do
  OUT=app/src/main/jniLibs/$(abi_dir "$ARCH")
  W=$WORK/$ARCH
  mkdir -p "$W"
  curl -fsSL "$REPO/dists/stable/main/binary-$ARCH/Packages" -o "$W/Packages"
  for pkg in proot libtalloc libandroid-shmem; do
    path=$(awk -v p="$pkg" '$1=="Package:"{x=($2==p)} x&&$1=="Filename:"{print $2; exit}' "$W/Packages")
    [ -n "$path" ] || { echo "package $pkg not found for $ARCH" >&2; exit 1; }
    echo "downloading $pkg for $ARCH ($path)"
    curl -fsSL "$REPO/$path" -o "$W/$pkg.deb"
    mkdir -p "$W/$pkg"
    (cd "$W/$pkg" && ar x "../$pkg.deb" && tar -xf data.tar.*)
  done

  P=$W/proot/data/data/com.termux/files/usr
  T=$W/libtalloc/data/data/com.termux/files/usr
  S=$W/libandroid-shmem/data/data/com.termux/files/usr
  mkdir -p "$OUT"
  cp "$P/bin/proot" "$OUT/libproot.so"
  cp "$P/libexec/proot/loader" "$OUT/libproot-loader.so"
  [ -f "$P/libexec/proot/loader32" ] && cp "$P/libexec/proot/loader32" "$OUT/libproot-loader32.so"
  cp "$(ls "$T"/lib/libtalloc.so.* | head -1)" "$OUT/libtalloc.so"
  cp "$S/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"
  patchelf --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
  # Every library proot needs must be in the APK or be an Android system library.
  for lib in $(patchelf --print-needed "$OUT/libproot.so" "$OUT/libandroid-shmem.so" "$OUT/libtalloc.so"); do
    case $lib in libc.so|libdl.so|libm.so|liblog.so) ;; *) [ -f "$OUT/$lib" ] || { echo "missing $lib" >&2; exit 1; } ;; esac
  done
  echo "done ($ARCH):"; ls -l "$OUT"
done
