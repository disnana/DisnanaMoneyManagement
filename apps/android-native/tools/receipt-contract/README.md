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
