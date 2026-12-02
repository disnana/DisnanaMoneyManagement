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

## WindowsからRustの家計処理を使う

Windows x64のMSVC向けRustツールチェーンで、`mane_finance` のデフォルト機能を無効にする。`FinanceIndex` の検索と収支集計をRustから呼び出せる。取引の検索順序、全角・半角をまたぐ日本語検索、振替手数料、立替・精算、整数の境界はテストで照合する。

```powershell
cd apps/android-native/rust
cargo test --locked --release --no-default-features --test finance_parity
cargo run --locked --release --no-default-features --example large_ledger -- 10000
```

同じコマンドを専用ブランチへの変更時にWindowsのGitHub Actionsランナーで実行する。10,000件の例では100件の検索結果を期待する。ランナー上の実行時間は参考値として記録する。Windows UIとSQLiteの接続はこの照合の範囲外。

`a8c2547` を Windows Server 2022 x64、Rust 1.100.1 (`x86_64-pc-windows-msvc`) で実行した。家計処理の3テストが通り、合成取引10,000件から100件を検索した。索引作成19.085 ms、初回全件検索0.835 ms、再検索の中央値0.760 ms、月別収支照会の中央値0.100 µs。仮想ランナー1回での観測で、Androidとの性能比較には使わない。[Actionsの検証ログ](https://github.com/disnana/DisnanaMoneyManagement/actions/runs/46862775347)

## Android 10でタブの状態を確認する

専用ブランチの `Native Android 10 navigation` は、KVMつきのAPI 29エミュレーターと合成取引100件でNative版の画面操作を確認する。4タブの遷移、直接選択による当月への切り替え、取引絞り込み・スクロール位置・選択日の復帰を確認する。Expoの基準コードに合わせ、直接選択時も取引種別の絞り込みを保持する。ローカルで同じ検証を行う場合は、720×1600、320 dpiの新規オフラインAPI 29エミュレーターで `python3 tools/tab-performance/android10_navigation.py --serial emulator-5554 app/build/outputs/apk/debug/app-debug.apk` を実行する。アプリのインストールと合成SQLiteデータの投入は検証スクリプトが行う。

デバッグビルド `ee45956` のAndroid 10試験では3件が通過した。4タブの遷移と、直接選択による当月への切り替えを確認した。取引を支出に絞ってスクロールし、分析へ移ってからAndroidの戻る操作を使うと、支出の絞り込みと表示中の行の位置（誤差3 px以内）が復元された。カレンダーで選択した日は取引入力の取消後と他タブからの戻りで復元され、直接タブを選び直すと一覧を表示した。取引種別の絞り込みは直接選択後も保持された。[Android 10の実行ログ](https://github.com/disnana/DisnanaMoneyManagement/actions/runs/46868799801)

## Androidでフレーム時間を比較する

合成データはこのコマンドで作る。`--sqlite` を省くと両版が読み込めるJSONバックアップになる。端末の現在月と日付を指定し、同じ出力を両版の検証用データとして使う。

```sh
python3 apps/android-native/tools/tab-performance/fixture.py synthetic-finance.db \
  --sqlite --month 2026-12 --through-day 1 --rows 1000
```

同じテスト端末に同じ合成データを入れ、対象月、タブ、画面サイズ、アニメーション設定を揃える。両版で計測前に同じ画面を表示し、操作が落ち着いてから Android の描画カウンターをリセットする。

```sh
adb -s "$serial" shell dumpsys gfxinfo "$package" reset
```

同じタブを1回押し、遷移先を確認したら直ちに以下を実行する。画面や操作を変えるたびにリセットと採取を繰り返す。

```sh
adb -s "$serial" shell dumpsys gfxinfo "$package" framestats > "$capture"
python3 apps/android-native/tools/tab-performance/frame-durations.py expo-tab.txt native-tab.txt
```

画面のウィンドウごとに、正常なタイムスタンプを持つ `Flags=0` の行について `FrameCompleted - IntendedVsync` の中央値と95パーセンタイルを出す。件数と除外件数も保存する。これは描画フレームの所要時間なので、押下から画面表示までの経過時間は別に測る。以前の起動ログは起動時の描画を含むため、タブ切り替えの比較から除く。

取引一覧では日ごとの見出しと各取引を個別の描画項目にした。同日に取引が集まる上記の合成データで、最初の表示、下へのスクロール、日をまたぐカードの境界、長押しで対象の取引が開くことを確認する。
