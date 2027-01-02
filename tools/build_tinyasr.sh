#!/bin/sh
# Builds libnin_asr.so for arm64-v8a, the one ABI this app ships: tinyasr (native/tinyasr, Rust)
# with its JNI bridge (native/jni), into OUT/arm64-v8a/. Called by the app's buildSpeechLibrary
# task, for voice typing with TinyASR (speech/).
#
# Needs cargo (rustup reads native/tinyasr/rust-toolchain.toml) and the Android NDK: ANDROID_NDK_HOME,
# else $ANDROID_HOME/ndk/$NDK_VERSION. Without either it says so and builds nothing, and the app
# ships without TinyASR voice typing, unless REQUIRED=1, when it fails instead.
#
# Usage: build_tinyasr.sh OUT [REQUIRED]
set -eu

OUT=$1
REQUIRED=${2:-0}
NDK_VERSION=27.2.12479018
API=24
ROOT=$(cd "$(dirname "$0")/.." && pwd)
TARGET_DIR="$ROOT/app/build/tinyasr"

skip() {
    if [ "$REQUIRED" = 1 ]; then
        echo "build_tinyasr: $1" >&2
        exit 1
    fi
    echo "build_tinyasr: $1; building without TinyASR voice typing" >&2
    rm -rf "$OUT"
    mkdir -p "$OUT"
    exit 0
}

command -v cargo >/dev/null 2>&1 || skip "no cargo"
NDK=${ANDROID_NDK_HOME:-}
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ]; then NDK="$ANDROID_HOME/ndk/$NDK_VERSION"; fi
[ -n "$NDK" ] && [ -d "$NDK" ] || skip "no Android NDK $NDK_VERSION"
BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
[ -d "$BIN" ] || skip "no NDK toolchain under $NDK"

rm -rf "$OUT"
# Paths on the build machine never enter the library.
PATH_FLAGS="--remap-path-prefix=$ROOT=/src --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=/cargo"
export CARGO_INCREMENTAL=0

(cd "$ROOT/native/tinyasr" && RUSTFLAGS="$PATH_FLAGS" cargo build --locked --release \
    --features c-api --target aarch64-linux-android --target-dir "$TARGET_DIR")
mkdir -p "$OUT/arm64-v8a"
# 16 KB pages, as libgl2jni.so: the libraries ship compressed (useLegacyPackaging) either way.
"$BIN/aarch64-linux-android$API-clang" -shared -fPIC -O2 -Wall -Wextra -Werror \
    -ffile-prefix-map="$ROOT"=/src \
    -I"$ROOT/native/tinyasr/include" \
    -o "$OUT/arm64-v8a/libnin_asr.so" \
    "$ROOT/native/jni/nin_asr.c" \
    "$TARGET_DIR/aarch64-linux-android/release/libtinyasr.a" \
    -Wl,--version-script="$ROOT/native/jni/exports.map" \
    -Wl,--gc-sections -Wl,--build-id=none -Wl,-z,max-page-size=16384 -s \
    -llog -lm
