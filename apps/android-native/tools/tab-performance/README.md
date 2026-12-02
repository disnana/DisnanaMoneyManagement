# タブ共通の集計を検証する

ホーム、取引、分析、口座が必要とする月別データを、現在の家計データと日付に紐づけて共有する。月と家計グループが同じなら集計済みの結果を使い、別の組み合わせや家計データの更新時はワーカー上で計算する。直近4組を保持する。残高には従来どおり未来日の取引を含めず、口座の絞り込みとカード明細も既存計算を使う。

以下は合成取引1,000件・10,000件のホスト計測。以前の4タブに相当する計算、共有データ作成、作成済みデータの参照を比べる。Linuxのホスト向け `libmane_finance.so` がある場合は、Rust JNIの索引作成込みと再利用時の月別照会も比較する。Compose、Androidでの操作時間、メモリ量はこの試験に含めない。

リポジトリのルートから、Kotlinコンパイラと `org.json:json:20250517` を指定して実行する。JNIの比較を省く場合は、`-Djava.library.path` を省く。

```sh
src=apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp
json=/path/to/json-20250517.jar
kotlinc -classpath "$json" "$src/data/FinanceDomain.kt" "$src/NativeCore.kt" \
  "$src/flows/FinanceTabData.kt" "$src/flows/CardCalculations.kt" \
  apps/android-native/tools/tab-performance/TabPerformance.kt -include-runtime -d /tmp/mane-tabs.jar
java -Djava.library.path=/path/to/host-rust -cp "/tmp/mane-tabs.jar:$json" \
  com.disnana.manechan.nativeapp.flows.TabPerformanceKt
```

Rustの既存索引は検索と日付別集計を保持する。索引の作成と転送に時間がかかるため、タブ操作で作り直さず、再利用を前提に次の処理移植を判断する。

`7c3e6a6` のホスト試験では、合成取引1,000件と10,000件で、共有前後の残高、月別収支、カード明細、家計グループの絞り込みが一致した。`7de2d98` ではRustテストがJNIありで5件、JNIなしで3件通り、JNIなしのWindows x86-64向け `cargo check` も通過した。Androidのタブ切り替えの所要時間とメモリ使用量は同一条件の端末試験で測る。

合成取引10,000件の再計測では、4タブ相当の重複計算の中央値が18.66 ms、共有データ作成が7.18 msだった。同じRust索引からの月別照会は1.67 µs、索引の作成込みは18.56 msだった。同時に別のビルドが動いていたホストでの計測値。
