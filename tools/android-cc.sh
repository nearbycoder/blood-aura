#!/bin/sh
# The C compiler Blood calls when it builds a world for Android (see android-worlds.mjs). It turns the
# flags for a Linux computer into Android ones, then calls the engine's own wrapper of the NDK's clang.
here=$(dirname "$0")
case "$*" in
  --version) exec "$BXR_NDK_CLANG" "$@" ;;
  *--target=*android*) exec "$here/../vendor/blood-xr/native/cc-android.sh" "$@" ;;
esac
n=$#
while [ "$n" -gt 0 ]; do
  arg=$1
  shift
  n=$((n - 1))
  case $arg in
    --target=*) continue ;;
    # Emulators don't all have the newest instructions.
    -march=x86-64-v3) arg=-march=x86-64-v2 ;;
    # Android keeps threads in libc, and before version 11 it can't read packed relocations.
    -lpthread | -Wl,-z,pack-relative-relocs) continue ;;
    # The same function under Android's name.
    *.ll) sed -i 's/@__errno_location\b/@__errno/g' "$arg" ;;
    -shared) set -- "$@" -Wl,-z,max-page-size=16384 ;;
  esac
  set -- "$@" "$arg"
done
exec "$here/../vendor/blood-xr/native/cc-android.sh" "--target=$AURA_ANDROID_TRIPLE" "$@"
