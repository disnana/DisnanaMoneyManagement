# マネーちゃん Native（実験版）

Expo版を基準にしたAndroid移植の研究ブランチです。比較基準はmainの `f5aeeab7cd826ea83df28b011c8ef2b92d1c9834` です。ネイティブ版のアプリIDは `com.disnana.mane_chan.native` で、既存版と同じ端末にインストールできます。

## ビルド

JDK 21、Android SDK 36、NDK 28.2.13676358、Rust 1.85以上とCargoを用意します。Gradleの依存取得にはGoogle Maven、Maven Central、Gradle Plugin Portalへの接続が必要です。WindowsはWSL2からRustのクロスビルドを実行します。

```sh
cd apps/android-native
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
./gradlew :app:assembleDebug :app:assembleRelease :app:bundleRelease
```

RustをGradleとは別にビルドする場合は `./build-rust-android.sh /path/to/jniLibs` が使えます。その出力を `-PmaneRustJniDir=/path/to/jniLibs` でGradleに渡せます。UIのコンパイル確認だけなら `-PmaneKotlinOnly=true` が使えます。デバッグAPKは `app/build/outputs/apk/debug`、未署名リリースAPKは `app/build/outputs/apk/release`、AABは `app/build/outputs/bundle/release` に生成されます。

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p com.disnana.mane_chan.native
cargo test --manifest-path rust/Cargo.toml --locked
cargo run --release --manifest-path rust/Cargo.toml --example large_ledger
```

Python 3.11以降、SDK Build Toolsとbundletoolを使って、3種類を同じコマンドで検証できます。アプリIDと表示名、Android 10への対応、Rustライブラリの4 ABI、ZIP整列、署名を照合し、SHA-256とサイズを出力します。

```sh
python3 tools/artifacts/verify.py \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" \
  --bundletool /path/to/bundletool.jar \
  app/build/outputs/apk/debug/app-debug.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk \
  app/build/outputs/bundle/release/app-release.aab
```

## 構成

- Composeの画面・ダイアログ・システムファイル選択をKotlinで管理します。配色の基準はExpoのAndroid用テーマです。
- 家計データをアプリ専用SQLiteに保存します。家計JSONの旧形式とバージョン付き形式の入出力を維持し、取引以外の元データも持ち運べるようにしています。
- Rustへの転送は検索対象スナップショットの構築時にまとめて行います。検索結果の位置だけをKotlinへ返します。小数を含む既存の家計では、精度を落とさず読めるようKotlinの経路を維持します。
- AIレシートのクライアントは既存API形式と同じ見積もり・ジョブを扱い、端末登録・Play Integrity・認証済み通信は注入する構成です。実験版アプリIDでの認証経路は未接続です。

## 比較と現在の範囲

[アーキテクチャ設計](docs/architecture.md) · [Expo版の基準一覧](docs/expo-baseline.md) · [互換性と性能の検証表](docs/parity-evidence.md) · [実装・未検証項目](docs/implementation-status.md) · [10万件の検索・集計比較](docs/ledger-benchmark.md)

この研究ブランチには、元のExpo版との比較と段階的な移植の記録を追加します。機能の確認結果は、実装、オフライン確認、Androidでの動作確認、Expo版との比較に分けて記録します。公開や本番署名に使う設定は含めません。
