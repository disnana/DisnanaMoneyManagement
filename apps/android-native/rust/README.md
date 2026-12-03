# Rust finance core

`NativeCore` indexes a snapshot of transactions. Kotlin resolves the visible ledger and the
category/account labels before sending the rows in one JNI packet. Search returns positions
in input order. It matches the normalized title, memo, counterparty, accounting subject,
category, source account, and destination account. Date bounds are inclusive.

Cash flow follows the Expo own-flow rules. Advances and reimbursements are omitted.
Transfers contribute their positive sum of fees as expenses. Internal sums use wide
integers, and a result outside the signed 64-bit range raises an error. Callers should use
the Kotlin path for fractional or otherwise unsupported legacy inputs and close each
native index when the snapshot is replaced.

`FinanceIndex::daily_cash_flow(from, through)` reads the given date range from the same
index in one call. It returns only dates with transactions, in ascending order, with the
same cash flow as a one-day `cash_flow` query, plus the transfer amount and transaction
count used by the calendar. It works in ordinary Rust with the `jni` feature disabled.

## Local checks

From the repository root with Rust 1.85.1 or newer:

```sh
cargo test --locked --manifest-path apps/android-native/rust/Cargo.toml
cargo run --locked --release --manifest-path apps/android-native/rust/Cargo.toml --example large_ledger -- 100000
```

The example reports timings for synthetic rows on the machine running it. Build and search
include the Rust index work. JNI marshalling, database reads, and UI are measured separately.

For an Android shared library, install the Rust target and point its linker environment variable
at the NDK clang wrapper for the corresponding ABI and the app's minimum API level. For x86_64
and API 26 on Linux:

```sh
rustup target add x86_64-linux-android
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android26-clang"
cargo build --locked --manifest-path apps/android-native/rust/Cargo.toml --release --target x86_64-linux-android
```

The Android JNI artifact is `libmane_finance.so`. The host build can be loaded by a JVM
to run `tests/kotlin/NativeCoreSmoke.kt` with the production Kotlin bridge.

## Windowsから共通コアを使う

AndroidのJNI接続は既定の `jni` 機能に含まれる。WindowsなどJavaを使わないRustアプリは、依存宣言で `default-features = false` を指定して `FinanceIndex` を直接使える。検索・日付別収支・金額検証が共通で、端末のUIとSQLiteへの接続は各アプリが担当する。

```sh
cargo test --locked --manifest-path apps/android-native/rust/Cargo.toml
cargo test --locked --no-default-features --manifest-path apps/android-native/rust/Cargo.toml
cargo check --locked --no-default-features --target x86_64-pc-windows-gnu \
  --manifest-path apps/android-native/rust/Cargo.toml
```

Rust 1.85.1のLinuxホストで、JNIあり5件、JNIなし3件のテストと、Windows x86-64 GNUターゲットのコンパイルチェックが通過した。Windowsアプリのリンク、起動、描画速度は確認項目。
