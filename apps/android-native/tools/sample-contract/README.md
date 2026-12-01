# サンプルデータの照合

アプリ内のサンプルはExpoの `createInitialSeedData` から作成したJSONです。日付は基準月からの相対値で保存し、読み込むときに端末の当月を適用します。

リポジトリのルートから実行します。

```sh
node apps/android-native/tools/sample-contract/generate-sample.mjs . \
  node_modules/typescript/lib/typescript.js /tmp/sample-finance.json
cmp /tmp/sample-finance.json apps/android-native/app/src/main/assets/sample-finance.json
```

生成時に4つの基準月でExpoが返す元データと照合します。ホストJVMでは `FinanceSampleFixture.kt` を `FinanceSample.kt`、`FinanceDomain.kt` と一緒に実行し、日付、カード請求月、残高、口座と取引の件数を確認できます。
