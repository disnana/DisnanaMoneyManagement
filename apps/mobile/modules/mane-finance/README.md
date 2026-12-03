# Expo Rust finance prototype

This module is for the dedicated development branch. It adds no JavaScript dependencies.
The portable Rust core is based on `research/android-native-parity` commit `a6ac998c1372d9f3c2a886d26bd8441429a50622`.
The existing MFI1 wire and JNI entry points are preserved. Expo sends MFI2, which leaves text
normalization to the same JavaScript runtime used by the TypeScript search. Both native adapters
keep the resulting Rust index in memory until JavaScript closes it or the native module is destroyed.

Generate only the native artifacts needed for the installation, before Expo prebuild.

- **Android** needs Rust 1.85.1+, Android NDK 28.2.13676358, and Rust targets for the selected ABIs.
  For a physical arm64 phone, install `aarch64-linux-android` with `rustup target add` and use
  `bash modules/mane-finance/build-native.sh android arm64-v8a` from `apps/mobile`.
  Match the app-build architecture selection to the generated ABIs. For an x86_64 emulator,
  switch both to `x86_64` and use the `x86_64-linux-android` Rust target.
- **iOS** needs macOS, Xcode, Rust 1.85.1+, and the `aarch64-apple-ios` Rust target for a physical
  phone. From `apps/mobile`, run `bash modules/mane-finance/build-native.sh ios device`.
  For an Apple Silicon simulator install `aarch64-apple-ios-sim` and use `ios simulator`.
  The Intel simulator target is `x86_64-apple-ios`. Each invocation replaces the generated
  XCFramework with the selected platform slice. Build a native app with Xcode / `expo run:ios`.
  Handset signing is handled by the usual Expo/Xcode configuration.

Rust end-to-end host tests do not exercise a physical device. With the checkout's Rust toolchain,
run `cargo test --locked --all-features --manifest-path apps/android-native/rust/Cargo.toml` at the repository root.
The JavaScript adapter falls back if the native module is missing, the packet exceeds 32 MiB,
a restored amount cannot be represented exactly, or text contains unpaired UTF-16 surrogates.
A query returns zero-based source positions rather than duplicating transaction records.
