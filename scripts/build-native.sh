#!/usr/bin/env bash
# Builds the tinyasr static library + the JNI wrapper (libtinyasr_jni.so) for
# the supported Android ABIs. Requires: Rust with Android targets, and the
# Android NDK (ANDROID_HOME / NDK_HOME set).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NATIVE="$ROOT/native"
OUT="$ROOT/app/src/main/jniLibs"
ABIS=(arm64-v8a armeabi-v7a x86_64)
API=24

NDK_HOME="${NDK_HOME:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/$(ls "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/ndk" | sort -V | tail -1)}"
if [ ! -d "$NDK_HOME" ]; then
    echo "NDK not found (set NDK_HOME or ANDROID_HOME). Tried: $NDK_HOME" >&2
    exit 1
fi
TC="$NDK_HOME/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"

# JDK include path for jni.h
if [ -n "${JAVA_HOME:-}" ] && [ -f "$JAVA_HOME/include/jni.h" ]; then
    JDK_INCLUDE="$JAVA_HOME/include"
elif command -v javac >/dev/null 2>&1; then
    JDK_INCLUDE="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include"
elif [ -d "/usr/lib/jvm/temurin-17-jdk-amd64" ]; then
    JDK_INCLUDE="/usr/lib/jvm/temurin-17-jdk-amd64/include"
    export JAVA_HOME="/usr/lib/jvm/temurin-17-jdk-amd64"
else
    echo "jni.h not found (set JAVA_HOME)" >&2
    exit 1
fi

cd "$NATIVE/tinyasr"

for abi in "${ABIS[@]}"; do
    case "$abi" in
        arm64-v8a) RUST_TARGET=aarch64-linux-android; CLANG_TRIPLE=aarch64-linux-android ;;
        armeabi-v7a) RUST_TARGET=armv7-linux-androideabi; CLANG_TRIPLE=armv7a-linux-androideabi ;;
        x86_64) RUST_TARGET=x86_64-linux-android; CLANG_TRIPLE=x86_64-linux-android ;;
        *) echo "unknown abi $abi" >&2; exit 1 ;;
    esac
    export CARGO_TARGET_"$(echo "$RUST_TARGET" | tr 'a-z-' 'A-Z_')"_LINKER="$TC/bin/${CLANG_TRIPLE}${API}-clang"

    # 32-bit ARM: the NEON SIMD kernels need the neon target feature enabled
    # (mandatory on every armeabi-v7a Android device anyway).
    if [ "$abi" = "armeabi-v7a" ]; then
        export RUSTFLAGS="-C target-feature=+neon"
    else
        unset RUSTFLAGS
    fi

    echo "==> Building tinyasr for $RUST_TARGET ..."
    cargo build --release --features c-api --target "$RUST_TARGET"
    STATIC="target/$RUST_TARGET/release/libtinyasr.a"
    [ -f "$STATIC" ] || { echo "missing $STATIC" >&2; exit 1; }

    mkdir -p "$OUT/$abi"
    echo "==> Linking libtinyasr_jni.so ($abi) ..."
    "$TC/bin/${CLANG_TRIPLE}${API}-clang" \
        -shared -O2 -fPIC \
        "$NATIVE/jni/tinyasr_jni.c" \
        -I "$NATIVE/jni/include" \
        -I "$JDK_INCLUDE" -I "$JDK_INCLUDE/linux" -I "$JDK_INCLUDE/darwin" \
        -o "$OUT/$abi/libtinyasr_jni.so" \
        "$STATIC" \
        -llog -lm
done

echo "Done. Output in $OUT:"
find "$OUT" -name "*.so"
