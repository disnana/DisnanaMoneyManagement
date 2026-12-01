# アプリロックとファイル選択の検証

`apps/android-native` からロックの状態遷移とファイル選択の結果受け渡しをJVMで確認します。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
locks=app/src/main/java/com/disnana/manechan/nativeapp/lock
kotlinc "$locks/LockStateMachine.kt" "$locks/PendingDocumentResults.kt" tools/app-lock/*.kt \
  -include-runtime -d "$qa_dir/lock-tests.jar"
for fixture in LockStateMachineTest PendingDocumentResultsCompatibilityTest PendingDocumentReattachmentTest; do
  java -cp "$qa_dir/lock-tests.jar" "com.disnana.manechan.nativeapp.lock.${fixture}Kt"
done
```

確認対象は、5秒の境界、認証のキャンセルと再試行、元の画面と同じ取引での再開、家計や添付世代が変わった場合の選び直し、Activity再作成、遅延したコールバックです。

Androidでは、試験機だけの画面ロック・指紋を設定し、アプリの設定から有効にします。起動と5秒以上の離席からの復帰、認証取消時の表示、画面回転、最近使ったアプリの画面、ランチャーアイコンを変えた後の起動を確認します。ファイル選択を5秒以上開いたあと、同じ画面に戻るJSON復元・Monemy取り込み・取引画像の追加は認証後に再開する設計です。長い離席後に書き出しやAIレシート画像選択を続けるときは選び直す必要があります。
