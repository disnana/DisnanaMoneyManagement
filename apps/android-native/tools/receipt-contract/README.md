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
