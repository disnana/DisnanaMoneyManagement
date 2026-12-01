#!/usr/bin/env bash
set -euo pipefail

app_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
output=${1:?usage: build-rust-android.sh OUTPUT_DIRECTORY [comma-separated-ABIs]}
abis=${2:-arm64-v8a,armeabi-v7a,x86,x86_64}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
ndk=${ANDROID_NDK_HOME:-${sdk:?Set ANDROID_HOME or ANDROID_NDK_HOME}/ndk/28.2.13676358}
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) printf '%s\n' 'Use Linux, macOS, or WSL2 for the Rust Android cross-build.' >&2; exit 2 ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
api=26
IFS=, read -r -a requested <<< "$abis"
for abi in "${requested[@]}"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android; clang="aarch64-linux-android${api}-clang" ;;
    armeabi-v7a) target=armv7-linux-androideabi; clang="armv7a-linux-androideabi${api}-clang" ;;
    x86) target=i686-linux-android; clang="i686-linux-android${api}-clang" ;;
    x86_64) target=x86_64-linux-android; clang="x86_64-linux-android${api}-clang" ;;
    *) printf 'Unknown Android ABI: %s\n' "$abi" >&2; exit 2 ;;
  esac
  linker_var="CARGO_TARGET_$(printf '%s' "$target" | tr 'a-z-' 'A-Z_')_LINKER"
  test -x "$toolchain/$clang"
  export "$linker_var=$toolchain/$clang"
  export CARGO_TARGET_DIR=${CARGO_TARGET_DIR:-"$app_dir/rust/target"}
  RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384" \
    cargo build --locked --release --manifest-path "$app_dir/rust/Cargo.toml" --target "$target"
  mkdir -p "$output/$abi"
  install -m 0644 "$CARGO_TARGET_DIR/$target/release/libmane_finance.so" "$output/$abi/libmane_finance.so"
done
