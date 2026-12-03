# Disnana Money Management — Windows 版（Rust + Slint）

モバイル版と同じ家計データ形式（SQLite・バックアップJSON）を使う、Windows ネイティブのデスクトップアプリです。WebView は使いません。

## 使い方
- `dmm-desktop.exe` を起動するだけです（インストール不要）。
- データの保存先: `%APPDATA%\Disnana Money Management\dmm.sqlite`（設定画面の「保存先を開く」で開けます）。
- 初回は空の状態で始まります。設定 → 「サンプルデータで置き換える」で試せます。
- ショートカット: Ctrl+N 追加 / Ctrl+Z 元に戻す / Ctrl+Y やり直す / Ctrl+F 検索 / Enter 編集 / Delete 削除 / Esc 閉じる

## 含まれる機能
ダッシュボード・取引（検索・複製・立替）・口座とカード請求・分析・計画（予算 / 貯蓄目標 / 購入計画 / 定期 / 立替）・Monemy CSV 取り込み・バックアップ・元帳切替、
税務（月別集計・所得税概算・消費税概算・仕訳帳と仕訳CSV・申告前チェック）。

## 含まれないもの
AIレシート読み取り・画像添付・同期（サーバー連携）。

## 税額について
所得税・消費税は概算です。申告前に税理士または国税庁の資料で確認してください。

## ビルド
```
cargo run -p dmm-desktop                       # 開発実行
cargo test --workspace                         # テスト
cargo build --release -p dmm-desktop           # Windows 上で
cargo build --release --target x86_64-pc-windows-gnu -p dmm-desktop   # Linux から（mingw-w64）
cargo run -p dmm-desktop --features screenshot --bin dmm-screenshot -- shots   # 画面をPNGに書き出し
```
