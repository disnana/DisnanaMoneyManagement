# 月送りジェスチャーの確認

`apps/android-native` から判定のホスト試験を実行する。出力は一時フォルダに置く。

```sh
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
kotlinc app/src/main/java/com/disnana/manechan/nativeapp/flows/MonthSwipeClassifier.kt \
  tools/month-swipe/MonthSwipeClassifierTest.kt -include-runtime -d "$qa_dir/month-swipe.jar"
java -jar "$qa_dir/month-swipe.jar"
```

32件の試験で、左24dp・右24dpとOSのジェスチャー幅、縦方向の許容幅、子要素が消費した入力、複数の指、取り消し、前月と翌月、距離と速度の境界を確認する。

Androidでは同じ合成家計でホーム・取引・分析・分析のカテゴリ詳細・口座詳細を開く。左右のスワイプで各1か月だけ切り替わること、縦スクロールや行タップで月が変わらないこと、画面端のシステムの戻る操作が通ることを確かめる。Android 10の三ボタンとジェスチャーナビに加え、操作時の振動設定も確認する。

Expo版基準の `apps/mobile/src/ui/MonthScreen.tsx` は前後ページを描画してスライドする。今回のネイティブ版は指を離したときに月を切り替える。縦スクロールとの干渉を抑えるため、動き始め方はAndroidのタッチしきい値と水平方向の優位を確認する。前後ページのアニメーションは今後の照合項目。
