# Android同一端末比較

このランナーはインストール済みの2アプリを、AB・BAの順で交互に起動し、生のADB出力を保存する。同じ端末で繰り返し測るための手順。実機での結果はまだない。

## 操作者が先に確認すること

1. 合成データ専用端末かテスト用Androidユーザーで、Expo版とネイティブ版を別パッケージとしてインストールする。比較ビルドのコミット、ビルド種別、ABI、配布形式と最適化条件を記録する。どちらも実際のリリース構成なら `release-comparison`。エミュレーター、Expo Go、デバッグ、開発サーバーなどを使う場合は `diagnostic` として記録し、リリース実機の値と混ぜない。
2. 同じ端末日時、表示サイズ、文字サイズ、向き、外観、モーション、画面更新レート、家計グループにする。端末の熱・省電力・バックグラウンド作業が変わると値が動くので、測定の前後に記録する。初回ガイドを両方で完了し、アプリロックと実アカウントは使わない。計測時の起動画面をホームに揃える。
3. 端末の当月と当日（上限28）でフィクスチャを1つ作る。両アプリのデータ管理から同一ファイルを復元する。復元は家計を置き換えるため合成データ専用プロファイルで行う。生成結果の取引数、月の収入・支出、残高、検索語 `ｺｰﾋｰ` の件数を両方で確認する。全体件数をUIで確認できない場合は両版のJSON再エクスポートから照合する。確認後ホームに戻る。フィクスチャは500/1万件などでも作れる。同一実行内の2アプリには同じ件数を使う。

```sh
python3 fixture.py fixture.json --month 2026-06 --through-day 12 --rows 10000
```

## 記録

`--serial` で操作を許可した端末を明示する。以下のパッケージ名、起動クラス、コミットは例なので実際のものに差し替える。ランナーがアプリのプロセスを終了したりHomeを押したりするため、実行中は端末を操作しない。

```sh
python3 compare.py --serial TEST_SERIAL \
  --expo com.example.expo/.MainActivity --native com.example.native/.MainActivity \
  --expo-content com.example.expo/.MainActivity --native-content com.example.native/.ManeContentActivity \
  --mode release-comparison --expo-build 'EXPO_SHA release' --native-build 'NATIVE_SHA release' \
  --fixture fixture.json --verified-setup '両版で1万件・月別収支・検索件数確認済み。同一ホーム/ライト/表示倍率' \
  --pairs 6 --settle 2 --output evidence
```

- `manifest.json` は端末とパッケージ情報、操作者の確認、フィクスチャのSHA-256、インストール済みbase/split APKごとのバイト数を記録する。APKの合計はその端末に配布されたファイルの合計で、AAB、ダウンロード量、データを含む全使用量とは別。
- `samples.csv` と各試行の `am start -W`、`dumpsys meminfo`、`dumpsys gfxinfo framestats` の生データを保存する。起動はプロセスのない状態からの起動と、Homeに戻した後にPIDが変わらない再起動で分ける。後者にはAndroidがHOTと判定する試行もある。古いOSでは判定が空欄になり得る。PIDの変化や起動失敗は除外理由として残す。
- CPUは起動後の `top` の2回目から、対象PIDの1秒区間の使用率を採る。対応しないOSやPIDが途中で変わる場合は空欄。起動中やスクロール中の負荷は、同じ操作に対する別のトレースで比較する。
- `am start -W` の時刻はOSの起動報告。取引一覧・操作準備完了までの時間、初回インストール直後、再起動直後のファイルキャッシュ削除は計測していない。メモリは同じ待ち時間後のPSS/RSS。取得できない値は空欄。フレーム統計は起動付近のアプリウィンドウのもの。フレームが少ない場合は率だけで判断しない。画面の完成・操作応答・長い一覧のフレームは、別途同じ合成操作と画面収録で確認する。
- ランチャーアイコンを選べるネイティブ版では、`--serial` と同じ端末を `adb -s TEST_SERIAL shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p com.disnana.mane_chan.native` で調べ、得られた入口を `--native` に指定する。ネイティブ版の `--native-content` には `com.disnana.mane_chan.native/com.disnana.manechan.nativeapp.ManeContentActivity` を指定する。Expo版も実画面を表示するActivityを `--expo-content` に指定する。
- `--expo-content` と `--native-content` は任意。指定すると各試行で `am start` の直前にランダムなマーカーを端末ログに記録する。計測後、ログ末尾1024件を最大5秒で検索し、マーカー後60秒以内にOSが記録した、指定Activityの最初の `Displayed` を探す。`content_first_frame_ms` は端末の単調時計で測ったマーカーから `Displayed` の記録までの時間で、端末内での `am` 呼び出しも含む。`content_os_displayed_ms` は同じイベントに記録されたOSの所要時間。元の `TotalTime` や `WaitTime` は引き続き `am start -W` の報告値で、ネイティブ版では入口Activityを指すことがある。[Androidの起動計測](https://developer.android.com/topic/performance/issues/launch-time)
- `content_display_status` に計測結果を記録する。イベントが出ない場合、マーカーが取得できない場合、ログ取得の失敗・タイムアウトは理由を残し、時間は空欄にする。同一プロセスの再表示ではOSが `Displayed` を出さない場合がある。ADBでログ全体を消去せず、Logcatの内容は保存しない。初回描画を比較するときは、両版で値が取得できた同条件の試行を用いる。家計データを画面に読み込み終えた時刻や入力可能になった時刻は別途確認する。
- 比較は同じ起動区分と同じ端末・データ条件のサンプルだけで行う。起動状態が混在した場合は分けて件数・中央値・範囲を残す。エミュレーターのホスト負荷やExpo Goのランチャー・デバッグ処理をアプリのリリース性能として解釈しない。

ホストで生成した1,000件のフィクスチャをExpo側の復元パーサーで読み込み、月別収支と検索10件を照合した。モックADBで8回分の交互実行と各出力を確認した。端末操作は未実施。
