# 添付の旧世代を回収する確認

取引データの復元・置き換えと同じSQLiteトランザクションで、直前の添付世代を回収一覧に追加します。次のアプリプロセスで、画面が画像を開く前に一覧を一度だけ読みます。切り替えた直後の画像を同じプロセスで消すと表示中の読み取りに干渉するため、次のプロセス起動を待ちます。

対象を1回の起動につき4世代、1世代につき2,048エントリに制限します。稼働中の世代は削除直前にもSQLiteで確認します。回収一覧にない世代と旧形式の添付先は保持します。ディレクトリのリンクをたどらず、削除を終えたあとに親ディレクトリを同期してSQLiteの回収記録を消します。途中で止まった世代は後続の起動で再試行します。

`apps/android-native` で次を実行します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
kotlinc app/src/main/java/com/disnana/manechan/nativeapp/attachments/RetiredAttachmentDirectory.kt \
  tools/attachment-retirement/RetiredAttachmentDirectoryFixture.kt -include-runtime -d "$qa_dir/check.jar"
java -jar "$qa_dir/check.jar"
```

合成ディレクトリだけを使って、上限で止まった後の再開、パスが外部を指すリンクの拒否、同期失敗、稼働中・追跡外・旧形式のファイルの保持を確認します。Androidではアプリのデバッグ試験用サンドボックスで、同じプロセス中は旧世代が残ること、プロセスを再起動すると退役済みの世代だけが消えることを確認します。

## Android 10のSQLiteとファイル操作

(a=) のようなシェル変数は不要です。Android SDK 36、JDK 21、Kotlinを含むGradleの `lib`、ローカル検証向け標準デバッグキーストアを使います。

```sh
bash tools/attachment-retirement/build-android-probe.sh   /path/to/android-sdk /path/to/gradle/lib /path/to/debug.keystore /tmp/retirement-probe.apk
adb install /tmp/retirement-probe.apk
adb shell am start -n dev.dmm.attachmentretirementqa/.AndroidProbeActivity --es phase prepare
adb logcat -d -s ManeRetirementProbe
adb shell am force-stop dev.dmm.attachmentretirementqa
adb shell am start -n dev.dmm.attachmentretirementqa/.AndroidProbeActivity --es phase verify
adb logcat -d -s ManeRetirementProbe
```

専用の空のエミュレーターで実行し、各段階のログに `PASS prepare` と `PASS verify` が出るまで待ちます。SQLiteを故意に失敗させて、家計の置き換えと世代の変更が共にロールバックすることも検証します。
