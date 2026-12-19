#!/bin/sh
set -eu

# Run under agent-heavy. ANDROID_NDK_HOME must point to an installed NDK.
root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ndk_bin=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/linux-x86_64/bin
export CARGO_TARGET_DIR=${CARGO_TARGET_DIR:-"$root/native/target"}

for pair in "x86_64-linux-android:x86_64:x86_64-linux-android27-clang" "aarch64-linux-android:arm64-v8a:aarch64-linux-android27-clang"; do
  target=${pair%%:*}
  rest=${pair#*:}
  abi=${rest%%:*}
  linker=${rest#*:}
  case "$target" in
    x86_64*) export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$ndk_bin/$linker" ;;
    aarch64*) export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_bin/$linker" ;;
  esac
  cargo build --manifest-path "$root/native/Cargo.toml" --locked --release --target "$target"
  mkdir -p "$root/app/build/generated/jniLibs/$abi"
  cp "$CARGO_TARGET_DIR/$target/release/libcolliescribe_engine.so" "$root/app/build/generated/jniLibs/$abi/"
done
