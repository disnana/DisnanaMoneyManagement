# マネーちゃん Nativeの構成

基準はExpo main `f5aeeab7cd826ea83df28b011c8ef2b92d1c9834`。Android 10を検証対象に含む実験版のアプリIDは `com.disnana.mane_chan.native` です。ComposeはOSの画面、入力、ファイル選択とアクセシビリティを担当します。

## 画面とデータの流れ

```mermaid
flowchart LR
  Platform["Androidの入力・ファイル選択"] --> Compose["Composeの画面"]
  Compose --> Repository["Kotlinの家計リポジトリ"]
  Repository --> SQLite["アプリ専用SQLite"]
  Repository --> Projection["家計・月別の表示データ"]
  Projection --> Compose
  Repository --> Search["検索用のスナップショット"]
  Search --> JNI["JNIの一括転送"]
  JNI --> Rust["Rustの取引インデックス"]
  Rust --> JNI
  Rust --- Windows["Windows x64のRust契約試験"]
  Repository --> Files["端末内添付とバックアップ"]
```

起動時に家計を読み、月と選択中の家計グループに合わせた残高、日計、分類をワーカーで用意します。同じスナップショットで各タブに表示データを共有します。Composeは選択状態やスクロール位置をタブ別に保存し、非表示タブの描画は解除します。更新時は新しい家計スナップショットから再計算します。Kotlinでの画面接続は [MainActivity.kt](../app/src/main/java/com/disnana/manechan/nativeapp/MainActivity.kt) にあります。

SQLiteは家計のメタデータと取引行を保存します。取引は日付・家計・振替元・振替先で索引を持ちます。並べ替えなどの設定更新はSQLiteトランザクション内で処理し、同時変更による上書きを検知します。添付を伴う復元は、ファイルを検証してからSQLiteで参照世代を切り替えます。旧世代は参照されなくなってから回収します。 [家計リポジトリ](../app/src/main/java/com/disnana/manechan/nativeapp/data/FinanceRepository.kt) · [添付バックアップ](../app/src/main/java/com/disnana/manechan/nativeapp/attachments/AttachmentBackupFormat.kt)

## Rustの再利用

Rustの取引インデックスは検索文字の正規化と日付・収支の集計を担当します。Androidでは検索対象をまとめて一度JNIに渡し、結果は元の配列に対する位置で返します。小数を含むデータは現在のKotlin経路で精度を維持します。JNIはCargoの機能として分離されており、Windowsでは同じRustライブラリをJNIなしでビルドできます。日次集計の追加APIも同じインデックスを使います。Androidのカレンダーは現在Kotlinで用意した日単位の表示データを使います。 [Rust APIとWindowsでの試験](../rust/README.md)

## AIレシートと認証

レシートの画面は見積もり、入力中の画像、ジョブの受付番号、取得済み結果を扱います。受付が不明だった場合は同じ番号で状態を確認します。合成応答を返すQAビルドを別アプリIDで用意し、端末署名を含む受付処理と画面の流れを機内モードで確認できます。

認証はGoogleとPlay Integrityの資格情報、端末署名、通信、セッション保存を個別に受け取ります。合成試験では署名付きの入場、発行ノードの割り当て、セッション更新、世代の競合とログアウトを確認します。実験版の標準ビルドから外部認証へつながる構成は未接続です。 [認証のオフライン契約](../tools/auth-contract/README.md) · [レシートの合成試験](../tools/receipt-contract/README.md)

## 完成時の検証

画面はExpo基準と同じAndroid 10上で、外観、押せる範囲、戻り先、状態の復帰を照合します。性能比較は同じ合成データを入れた双方のビルドで行います。成果物の署名有無、ABI、AABの構造は完成したコミットで改めて検証します。 [互換性一覧](parity-evidence.md) · [性能の実測](android-release-performance.md) · [到達点と残件](implementation-status.md)
