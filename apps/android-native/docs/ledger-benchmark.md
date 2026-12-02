# 取引10万件のホスト計測

Expo基準 `f5aeeab7cd826ea83df28b011c8ef2b92d1c9834` の共通TypeScriptコードと、Androidネイティブ版のRust取引索引をLinux x86-64上で測定した。Expo側はBun 1.4.4で `createTransactionSearch`、`normalizeTransactionSearch`、`computeMonthCashFlow` を直接実行した。AndroidのHermes、Compose、SQLite読込、JNIの転送、画面描画は計測対象外。

## 再現手順

リポジトリのルートで実行する。Bun側の計測に依存パッケージの追加は不要。

```sh
bun apps/android-native/tools/bench-expo-ledger.ts 100000
cargo run --locked --release --manifest-path apps/android-native/rust/Cargo.toml --example large_ledger -- 100000
```

- Expoホスト計測は [bench-expo-ledger.ts](../tools/bench-expo-ledger.ts)。
- Rustホスト計測は [large_ledger.rs](../rust/examples/large_ledger.rs)。
- Expoの比較対象は [取引検索](../../../packages/core/src/utils/transactionSearch.ts) と [月別収支](../../../packages/core/src/utils/metrics.ts)。

両方のフィクスチャは、2026年の12か月に同じ日付・金額・収支区分で10万件を配置する。101件に1件は「コーヒー領収書」で始まり、半角カナ検索 `ｺｰﾋｰ` で同じ順序の991件が該当する。6月の集計は収入0円、支出115,274,934円、差引−115,274,934円。合成取引の日付と収支区分のパターン上、6月は支出のみ。回収と立て替えの除外規則はフィクスチャにも含まれる。計測とは別に、同じ10万件をRustのホストJNIライブラリへ渡し、991件すべての位置と6月の3つの金額がExpo側と一致することを確認した。

## 結果

Expo側はIntel Xeon Platinum 8573CのLinux環境で3プロセスを順次実行した中央値。括弧は3プロセスの範囲。Rust側は同ホスト環境で別の時点に取得したリリースビルド1回の値。計測中のほかの処理やCPU割当は揃えていない。

| 処理 | Expo共通コード（Bun） | Rustリリースビルド |
|---|---:|---:|
| 検索を使える状態にする | 0.099 ms（0.084–4.142 ms）、検索関数を生成 | 325 ms、全件の検索と日付集計の索引を作成 |
| 初回、全件検索 | 314.095 ms（239.387–355.187 ms） | 9.85 ms、作成済みの索引を全件走査 |
| キャッシュを外した再検索 | 236.736 ms（188.388–329.971 ms） | 9.44 ms、索引を再走査 |
| 同じ取引配列・同じ検索語でキャッシュを使う | 2.138 µs（1.752–2.370 µs） | 計測項目なし |
| 月別収支の初回呼び出し | 119.134 ms（110.902–167.390 ms）、12か月の振り分けと6月の集計 | 日付索引の作成に含まれる |
| 月別収支の再呼び出し | 0.051 µs（0.049–0.077 µs）、同じ集計結果を返す | 0.42 µs、日付索引で期間を集計 |

再検索は11回の中央値。Expoの全件再検索では別の検索語で直前の検索結果を外し、カテゴリ・口座名キャッシュを維持した。Expoのキャッシュ時間は10万回の1回あたり平均を11バッチ測定した中央値で、検索にクエリの正規化も含む。Rustの集計時間は索引作成後の個別呼び出し11回の中央値。マイクロ秒の値は異なる計測方法の目安。

取引の変更後には、Expoは新しい配列でキャッシュを作り直し、Rustは新しいスナップショットで索引を作る。初回と再利用の負荷の位置が異なる。Androidでの体感を確認するには、同じ合成取引を使用し、起動、索引の再作成、入力中の検索、一覧描画を同じ端末で測定する。

## Windows x64での日次API検証

`276f773` をWindows Server 2022のx64 MSVC環境で実行しました。Rust 1.100.0、リリース構成、JNIなしで5件が合格しました。新規の日次APIでは、同日の収支、振替額、取引件数、うるう日、i64範囲外の出力拒否を検証しました。

合成取引10,000件でインデックス構築は23.406 ms、初回の全件検索は1.160 ms、ウォームの全件検索中央値は0.768 msでした。既存の月全体収支クエリは中央値0.100 µsでした。新規の日次APIと画面描画はこの時間計測に含めていません。 [Windows CI](https://github.com/disnana/DisnanaMoneyManagement/actions/runs/46888634680/job/143486385854)
