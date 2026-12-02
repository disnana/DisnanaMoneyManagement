# レシート画像の切り抜きの検証

画像選択後にプレビューを開き、四隅の枠をユーザーが操作できます。全体または選んだ範囲を確定した場合だけ、元のJPEGまたはPNGと同じ形式で再エンコードし、下書きに追加します。元のファイルは変更しません。

「写真から選ぶ」はAndroidの写真ピッカーを使い、利用できない場合はAndroidXのドキュメント選択にフォールバックします。写真ライブラリから選んだ静止画は、Android 9以降で対応する形式なら切り抜いてJPEGに変換できます。JPEGとPNGはファイル経由と同じ検査を行い、PNGはPNGで保存します。JPEG・PNG・静止WebP・HEIC・アニメーションWebPの合成画像で、対応形式の選択、送信前の形式、アニメーションの拒否を端末で確認します。

編集画面が保持するのは一時コピーと長辺1,280以下のプレビューです。確定処理はIO上で直列に実行し、選択した範囲から切り出してから縮小します。作業用の画像は長辺4,096・面積8,388,608ピクセルを上限とします。幅の広い高解像度画像はメモリ上限に合わせて縮小してから表示します。出力には1枚、下書き全体、端末の容量上限を適用します。閉じた編集から遅れて返った結果は下書きに残りません。

JDK 21、Node.js 22以降、Kotlinコンパイラーの入ったGradleの `lib`、Android SDKの `android.jar` と `org.json:json:20250107` を使います。リポジトリのルートで実行します。

```sh
qa=apps/android-native/tools/receipt-crop
gradle_lib=/path/to/gradle/lib
bash "$qa/check-geometry.sh" "$PWD" "$gradle_lib"
bash "$qa/check-corners.sh" "$PWD" "$gradle_lib"
bash "$qa/check-encoding-buffer.sh" "$PWD" /path/to/android.jar "$gradle_lib" /path/to/json.jar
```

先頭2つはExpo基準 `f5aeeab` から元の座標関数を取得し、合成した切り抜き・縮小・表示サイズ313ケースと四隅の操作360ケースを照合します。最後の試験はAndroid SDKに対してファイル処理をコンパイルし、上限ぴったり、超過、異なる書込みサイズのバイト配列を確認します。Androidでのデコード・再エンコード、画面操作、TalkBackとメモリの実測には端末での試験が必要です。
