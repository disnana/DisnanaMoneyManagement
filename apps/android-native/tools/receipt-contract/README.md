# AIレシートのオフライン契約確認

Composeに依存しないKotlinクライアントを対象にします。合成レスポンスと注入した通信実装を使います。実際のアカウント、認証情報、ネットワークは使いません。

```sh
cd apps/android-native
client=app/src/main/java/com/disnana/manechan/nativeapp/receipt
kotlinc -classpath /path/to/json-20250107.jar \
  "$client/ReceiptClient.kt" "$client/ReceiptJson.kt" "$client/ReceiptModels.kt" \
  tools/receipt-contract/ContractTest.kt -include-runtime -d /tmp/mane-receipt-contract.jar
java -cp /tmp/mane-receipt-contract.jar:/path/to/json-20250107.jar \
  com.disnana.manechan.nativeapp.receipt.ContractTestKt
```

`json-20250107.jar` はMaven Centralの `org.json:json:20250107` です。見積もり・APIパス・リクエスト・タイムアウト・結果読込・送信結果不明時の停止を確認します。

## 下書きと受付の確認

同じ注入通信にメモリ上のテスト用受付ストアを組み合わせます。画像のグループ分け・順序・枚数制限、送信前の受付番号の保存、送信結果不明・中断後の GET での再確認、アカウントの分離、受付の終了条件を確認します。

```sh
cd apps/android-native
client=app/src/main/java/com/disnana/manechan/nativeapp/receipt
kotlinc -classpath /path/to/json-20250107.jar \
  "$client/ReceiptClient.kt" "$client/ReceiptJson.kt" "$client/ReceiptModels.kt" \
  "$client/ReceiptDraft.kt" "$client/ReceiptWorkflow.kt" \
  tools/receipt-contract/WorkflowFixture.kt -include-runtime -d /tmp/mane-receipt-workflow.jar
java -cp /tmp/mane-receipt-workflow.jar:/path/to/json-20250107.jar \
  com.disnana.manechan.nativeapp.receipt.WorkflowFixtureKt
```

実機の Android ストレージ、画像選択画面、通信実装はこの確認の対象外です。

## Androidの通常導線から試す

`apps/android-native` で `./gradlew :app:assembleReceiptQa` を実行すると、別のアプリID `com.disnana.mane_chan.native.receiptqa` で「マネーちゃん 端末内レシートQA」が生成されます。Gradle・SDK・NDK・Rustの準備は[ネイティブ版のビルド手順](../../README.md)と共通です。テスト端末にQAのAPKを入れ、初回ガイドを閉じてホームの「レシートを読み取る」ボタンを押します。標準の画面遷移、アプリロック、SQLiteを使い、既存アプリと別のストレージに保存します。

合成の書類で撮影・写真・ファイルの各経路を試します。送信を確定すると端末内で受付と合成結果を生成し、保存済み結果から支出登録まで確認できます。送信時の画像データは保存せず、合成結果だけを保持します。外部通信権限やログイン設定は不要です。通常の `debug` と `release` には、この接続や合成データが入らず、その構成のAIレシートは未接続の案内を表示します。

オフラインのレシート検証APKと合成JPEG・PNGを使い、Android 10のファイル選択から次を確認します。

1. 空の下書きで画像を2枚選び、順に切り抜きを確定する。書類が2件、各1ページになることを確認する。
2. 既存の書類にページを追加し、最初の切り抜きをキャンセルして次の画像だけ確定する。選んだ書類にだけそのページが追加されることを確認する。
3. ピッカーで選択をキャンセルする。下書きは維持され、同じボタンから再び選べることを確認する。
4. ピッカーで残り枚数を超えて選べる端末では、全件が拒否されることを確認する。再ロックを経由する試行では、解除後にファイル選択のやり直しが案内されることを確認する。
5. 「カメラで撮影」で合成の書類を撮り、共有ギャラリーに出力されず、切り抜きを確定すると下書きに1ページだけ追加されることを確認する。撮影キャンセル・カメラ未搭載・再ロックで下書きが増えず、撮影用キャッシュが残らないことを確認する。
6. 複数ページの下書きでサムネイルを押し、拡大表示が選んだページか確認する。「閉じる」とAndroidの戻るをそれぞれ試し、並び順とスクロール位置が戻ることを確認する。
7. 切り抜き画面の「撮り直す」「選び直す」から同じ種類の入口を開く。取消・読込失敗では元の画像と枠が残ることを確認する。選び直し成功時は枠が全体に戻り、後続ページの順序と書類が維持されることを確認する。

## 通信診断

QA版の「設定」→「Googleアカウント」で通信診断を有効にします。画像なしのテストを2回実行します。最初はQAパッケージのAndroid Keystoreで合成チャレンジを署名・検証し、成功した場合は結果の表示だけが出ます。次は擬似HTTP 503がログに1件追加されます。機内モードで同じ結果になることを確認します。共有はAndroidの共有シートを開くところまでとし、送付は不要です。ログの選択、消去、スイッチOFFでの即時クリア、再起動後にスイッチだけが残ることを確認します。

JVMでは、次のコマンドで通信状態を合成し、OFF時の記録停止、成功時の無記録、40件上限、ノードと相関IDの検証、ログ消去後に遅れて返った通信の無視、レスポンス本文やIDが記録されないことを検証できます。`json` と `coroutines` は `org.json:json` と `kotlinx-coroutines-core-jvm` のJARです。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
client=app/src/main/java/com/disnana/manechan/nativeapp/receipt
json=/path/to/json-20250107.jar
coroutines=/path/to/kotlinx-coroutines-core-jvm.jar
kotlinc -classpath "$json:$coroutines" \
  "$client/ReceiptClient.kt" "$client/ReceiptModels.kt" "$client/ReceiptJson.kt" "$client/ReceiptDiagnostics.kt" \
  tools/receipt-contract/DiagnosticsFixture.kt -include-runtime -d "$qa_dir/diagnostics.jar"
java -cp "$qa_dir/diagnostics.jar:$json:$coroutines" com.disnana.manechan.nativeapp.receipt.DiagnosticsFixtureKt
```

## 端末署名

Expo基準 `f5aeeab` の `androidProof.ts` と `DeviceProofModule.kt` に合わせて、UTF-8のSHA-256、チャレンジの有効時間、P-256のDER署名とパディングなしのBase64URLを確認します。次のJVMテストはメモリ上の一時鍵を使います。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
proof=app/src/main/java/com/disnana/manechan/nativeapp/proof
kotlinc "$proof/DeviceProof.kt" tools/receipt-contract/DeviceProofFixture.kt \
  -include-runtime -d "$qa_dir/proof.jar"
java -jar "$qa_dir/proof.jar"
```

### 署名つきの受付と結果取得

QA版では、画像送信を確定する操作と受付の再確認も端末署名を通ります。合成ノードがチャレンジと署名、同じ送信バイトを照合し、結果のみを端末内に保存します。HTTPやログイン環境は使用しません。

JVMで、一時鍵・合成ノードを使って送信前の期限切れやアカウント変更、送信後の応答消失を再現できます。失われた応答の後は、同じ受付IDに対してGETのみが行われることを確認します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
native=app/src/main/java/com/disnana/manechan/nativeapp
json=/path/to/json-20250107.jar
coroutines=/path/to/kotlinx-coroutines-core-jvm.jar
kotlinc -classpath "$json:$coroutines" "$native/proof/DeviceProof.kt" \
  "$native/receipt/ReceiptClient.kt" "$native/receipt/ReceiptModels.kt" "$native/receipt/ReceiptJson.kt" \
  "$native/receipt/ReceiptWorkflow.kt" "$native/receipt/ProvedReceiptTransport.kt" \
  tools/receipt-contract/ProvedReceiptTransportFixture.kt -include-runtime -d "$qa_dir/proved-receipt.jar"
java -cp "$qa_dir/proved-receipt.jar:$json:$coroutines" com.disnana.manechan.nativeapp.receipt.ProvedReceiptTransportFixtureKt
```

## 支出への変換と端末保存用の結果

Expo版の金額・明細マッピングをKotlinで再現し、金額の上限、日付、カテゴリ選択も確認します。端末保存用の合成結果をクライアントと同じパーサーで読み直し、支払いの要約とカードの下4桁を保存し、4桁以外は保存しないことと受付IDの照合を確認します。

```sh
cd apps/android-native
native=app/src/main/java/com/disnana/manechan/nativeapp
sdk=/path/to/android-sdk/platforms/android-36/android.jar
json=/path/to/json-20250107.jar
kotlinc -classpath "$sdk" \
  "$native"/data/*.kt \
  "$native/receipt/ReceiptClient.kt" "$native/receipt/ReceiptJson.kt" "$native/receipt/ReceiptModels.kt" \
  "$native/receipt/ReceiptExpenseImport.kt" "$native/receipt/LocalReceiptResultStore.kt" \
  tools/receipt-contract/ReceiptExpenseImportFixture.kt tools/receipt-contract/LocalReceiptResultFixture.kt \
  -include-runtime -d /tmp/mane-receipt-import-checks.jar
java -cp "/tmp/mane-receipt-import-checks.jar:$json" \
  com.disnana.manechan.nativeapp.receipt.ReceiptExpenseImportFixtureKt
java -cp "/tmp/mane-receipt-import-checks.jar:$json" \
  com.disnana.manechan.nativeapp.receipt.LocalReceiptResultFixtureKt
```

Android SDKのスタブはコンパイルに使います。Composeでの操作、実際のSQLite書き込み、Androidの `AtomicFile` と認証は実機確認が必要です。

## 複数履歴と画面復帰

`apps/android-native` から実行します。ファイルI/Oのテスト用 `Context` と `AtomicFile` を使い、旧形式の読み込み、複数件の並び、取得期限後も保存済みの結果が残ること、結果の個別削除、アカウント分離、画面復帰を確認します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
client=app/src/main/java/com/disnana/manechan/nativeapp/receipt
json=/path/to/json-20250107.jar
kotlinc -classpath "$json" \
  "$client/ReceiptClient.kt" "$client/ReceiptModels.kt" "$client/ReceiptJson.kt" "$client/LocalReceiptResultStore.kt" \
  "$client/LocalReceiptDestination.kt" tools/receipt-contract/history/*.kt -include-runtime -d "$qa_dir/history.jar"
java -cp "$qa_dir/history.jar:$json" com.disnana.manechan.nativeapp.receipt.HistoryFixtureKt
java -cp "$qa_dir/history.jar:$json" com.disnana.manechan.nativeapp.receipt.DestinationFixtureKt
```

## 保存済み結果からの復旧

画面で受付を確認すると、取得済みの結果を先に探し、保存が確定した場合にだけ該当する受付を解除します。合成結果で保存や解除を故意に失敗させ、リトライで同じジョブを再送信せず復旧することを確認します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
client=app/src/main/java/com/disnana/manechan/nativeapp/receipt
json=/path/to/json-20250107.jar
kotlinc -classpath "$json" \
  "$client/ReceiptClient.kt" "$client/ReceiptModels.kt" "$client/ReceiptJson.kt" \
  "$client/ReceiptWorkflow.kt" tools/receipt-contract/RecoveryFixture.kt -include-runtime -d "$qa_dir/recovery.jar"
java -cp "$qa_dir/recovery.jar:$json" com.disnana.manechan.nativeapp.receipt.RecoveryFixtureKt
```

## レシート画面の外で結果を受け取る

アプリが再開済みでロック画面が閉じている間は、レシート画面を離れても保留の受付を照会します。画像を再送せず、結果を端末に保存できた時点で受付番号を消します。解決済み・受信期限切れ・認証エラーや失敗上限では照会を止め、履歴と明示的な再確認を残します。

`ForegroundReceiverFixture.kt` は、`ReceiptClient.kt`、`ReceiptJson.kt`、`ReceiptModels.kt`、`ReceiptWorkflow.kt`、`ReceiptReceiver.kt` を含め、`org.json:json` と `kotlinx-coroutines-core-jvm` をクラスパスに置いて実行します。画面を閉じた状態への引継ぎ、取消中に届いた応答の拒否、受付前の待機とPOSTの重複がないことを確かめます。Android 10の合成QAでは先行ジョブと異なる受付番号を試験パッケージ内に置き、レシート画面を開かずホームに留まった状態で保存されることを確認します。
