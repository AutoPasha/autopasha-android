#!/usr/bin/env bash
# Пересобрать libapasr.so (tinyasr + мост jni.c) для телефонов. Нужны cargo с целями
# aarch64-linux-android, armv7-linux-androideabi и Android NDK (ANDROID_NDK_HOME).
# Готовые .so лежат в app/src/main/jniLibs — gradle их сам не собирает.
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
REV=39021c5372df3d311c9968583c60331e03ab097b
SRC="${TINYASR_SRC:-$PWD/.cache/tinyasr}"
if [ ! -d "$SRC" ]; then
  git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/dkaraush/tinyasr "$REV"
  git -C "$SRC" checkout -q FETCH_HEAD
fi
BIN="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin"
for pair in aarch64-linux-android:arm64-v8a:aarch64-linux-android24 \
            armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi24; do
  IFS=: read -r target abi cc <<<"$pair"
  # NEON у armv7 включаем явно: без него распознавание не успевает за речью.
  flags=""
  [ "$abi" = armeabi-v7a ] && flags="-C target-feature=+neon"
  RUSTFLAGS="$flags" CARGO_PROFILE_RELEASE_TRIM_PATHS=all \
    cargo build -q --release --features c-api --target "$target" --manifest-path "$SRC/Cargo.toml"
  out="../app/src/main/jniLibs/$abi"
  mkdir -p "$out"
  "$BIN/$cc-clang" -shared -fPIC -O2 -s -I "$SRC/include" jni.c "$SRC/target/$target/release/libtinyasr.a" \
    -lm -ldl -llog -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -o "$out/libapasr.so"
  ls -l "$out/libapasr.so"
done
