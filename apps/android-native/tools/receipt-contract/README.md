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
