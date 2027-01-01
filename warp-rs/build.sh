#!/bin/sh
# Builds the WARP helper into the APK's native lib folders, once per CPU type. It is a program, not a library: Android only
# unpacks files named lib*.so. Needs Rust (rustup) and an Android NDK (ANDROID_NDK_HOME, else the newest in the SDK).
# Env: TEST_X86=1 adds the emulator's CPU type (never for a release: it only makes the APK bigger).
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
NDK=${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}
BIN=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -1)
build() { # $1 = ABI folder, $2 = Rust target, $3 = clang target
  rustup target add "$2"
  V=$(echo "$2" | tr - _)
  # 16 KB pages: Android 15 phones may use them
  env "CC_$V=$BIN/$3-clang" "AR_$V=$BIN/llvm-ar" "CARGO_TARGET_$(echo "$V" | tr a-z A-Z)_LINKER=$BIN/$3-clang" \
    RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384" cargo build --release --locked --bin warp --target "$2"
  mkdir -p ../jni/"$1"
  cp "target/$2/release/warp" ../jni/"$1"/libwarp.so
}
build arm64-v8a aarch64-linux-android aarch64-linux-android26
build armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi26
[ -z "$TEST_X86" ] || build x86_64 x86_64-linux-android x86_64-linux-android26
