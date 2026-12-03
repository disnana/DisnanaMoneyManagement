#!/usr/bin/env bash
set -euo pipefail

module_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd "$module_dir/../../../.." && pwd)
native="$repo/apps/android-native"

case "${1:-}" in
  android)
    bash "$native/build-rust-android.sh" "$module_dir/android/src/main/jniLibs" "${2:-arm64-v8a,armeabi-v7a,x86,x86_64}"
    ;;
  ios)
    test "$(uname -s)" = Darwin || { printf '%s\n' 'iOS needs macOS with Xcode.' >&2; exit 2; }
    export CARGO_TARGET_DIR=${CARGO_TARGET_DIR:-"$native/rust/target"}
    export IPHONEOS_DEPLOYMENT_TARGET=${IPHONEOS_DEPLOYMENT_TARGET:-16.4}
    case "${2:-device}" in
      device) targets=(aarch64-apple-ios) ;;
      simulator)
        case "$(uname -m)" in
          arm64) targets=(aarch64-apple-ios-sim) ;;
          x86_64) targets=(x86_64-apple-ios) ;;
          *) printf '%s\n' 'Unsupported macOS host architecture.' >&2; exit 2 ;;
        esac
        ;;
      *) printf '%s\n' 'Choose device or simulator.' >&2; exit 2 ;;
    esac
    args=()
    for target in "${targets[@]}"; do
      cargo rustc --locked --release --manifest-path "$native/rust/Cargo.toml" --lib \
        --target "$target" --no-default-features --features c-api --crate-type staticlib
      args+=(-library "$CARGO_TARGET_DIR/$target/release/libmane_finance.a" -headers "$module_dir/ios/include")
    done
    output="$module_dir/ios/ManeFinanceCore.xcframework"
    stage=$(mktemp -d "$module_dir/ios/.mane-finance.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    xcodebuild -create-xcframework "${args[@]}" -output "$stage/ManeFinanceCore.xcframework"
    rm -rf -- "$output"
    mv -- "$stage/ManeFinanceCore.xcframework" "$output"
    ;;
  *)
    printf '%s\n' 'Usage: build-native.sh android [comma-separated ABIs] | ios [device|simulator]' >&2
    exit 2
    ;;
esac
