# クレジット表示の検証

Expoの `f5aeeab` に合わせ、残高、利用可能分と失効分、履歴のカーソル、失効日と履歴の並びを照合します。履歴の追加は取得開始時のスナップショットとカーソルに限り、重複した履歴と基準より新しい履歴は追加しません。履歴の日時は日本時間で表示します。同時刻のID順はNative版では文字列順、Expo版では端末の照合順です。

## JVM

`apps/android-native` から実行します。`json` には `org.json:json:20250107` のローカルJARを指定します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
credits=app/src/main/java/com/disnana/manechan/nativeapp/credits
qa=app/src/receiptQa/java/com/disnana/manechan/nativeapp/receipt
json=/path/to/json-20250107.jar
kotlinc -classpath "$json" "$credits/CreditWallet.kt" "$credits/CreditWalletPresentation.kt" \
  "$qa/SyntheticCreditWallet.kt" tools/credit-contract/*.kt -include-runtime -d "$qa_dir/wallet.jar"
for name in WalletFixture WalletPresentationFixture WalletQaFixture; do
  java -cp "$qa_dir/wallet.jar:$json" "com.disnana.manechan.nativeapp.credits.${name}Kt"
done
```

## 端末内QA

`receiptQa` ビルドの「設定」から「Googleアカウント」を開きます。合成のIDと担当ノードのコピー、再読み込み、240 CRの残高、期限付き160 CRと期限なし80 CRを確認します。「以前の履歴を表示」を押す前は付与と消費の2件。押した後は失効した40 CRが2026年11月12日12時05分の位置に1件だけ出て、さらに古い付与が下に並びます。通常のdebugとreleaseは未接続の案内を表示します。
