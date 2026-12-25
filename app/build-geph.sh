#!/usr/bin/env bash
# Build geph5-client (MPL-2.0) for arm64+armv7 from pinned official source.
# Args: $1=output jniLibs dir  $2=tmp dir
set -euo pipefail
OUT="$1"; TMP="$2"
PIN=36d4053f051e3a3d9f462e387f8d879ced88cb2a
export PATH="$HOME/.cargo/bin:$PATH"
if ! command -v rustup >/dev/null; then
  curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal
fi
rustup toolchain install stable --profile minimal
rustup target add aarch64-linux-android armv7-linux-androideabi
command -v cargo-ndk >/dev/null || cargo install cargo-ndk --locked
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  ANDROID_NDK_HOME="$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
export ANDROID_NDK_HOME
echo "geph: NDK=$ANDROID_NDK_HOME"
[ -n "$ANDROID_NDK_HOME" ] && [ -d "$ANDROID_NDK_HOME" ]
SRC="$TMP/geph5"
if [ ! -d "$SRC/.git" ]; then
  git clone --filter=blob:none https://github.com/geph-official/geph5.git "$SRC"
fi
git -C "$SRC" checkout -f "$PIN"
cd "$SRC/binaries/geph5-client"
export CARGO_TARGET_DIR="$TMP/geph5-target" CARGO_INCREMENTAL=0
for abi in arm64-v8a armeabi-v7a; do
  cargo ndk -t "$abi" --platform 21 build --locked --release \
    --features aws_lambda --bin geph5-client
done
mkdir -p "$OUT/arm64-v8a" "$OUT/armeabi-v7a"
cp "$CARGO_TARGET_DIR/aarch64-linux-android/release/geph5-client" "$OUT/arm64-v8a/libgeph.so"
cp "$CARGO_TARGET_DIR/armv7-linux-androideabi/release/geph5-client" "$OUT/armeabi-v7a/libgeph.so"
STRIP="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
"$STRIP" "$OUT/arm64-v8a/libgeph.so" "$OUT/armeabi-v7a/libgeph.so" || true
ls -lh "$OUT/arm64-v8a/libgeph.so" "$OUT/armeabi-v7a/libgeph.so"
