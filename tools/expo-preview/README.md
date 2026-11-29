# Expo Go UIプレビュー

AndroidのExpo Goで、AIレシートの結果編集とアカウント画面をサンプルデータで確認できます。同じ画面コンポーネントを読み込み、ログイン、解析通信、診断ログ、支出登録はプレビュー内のサンプル操作として扱います。

## EAS Updateで開く

Actionsの「Publish Android UI preview to Expo Go」にある最新の成功した実行を開き、SummaryのQRをAndroidのExpo Goで読み取ります。確認画面はEAS Updateの `ui-preview` チャネルに公開されます。

## 開発PCで起動する

リポジトリでモバイル依存をインストールし、開発PCとスマートフォンを同じネットワークに接続します。

```sh
(cd apps/mobile && bun install --frozen-lockfile)
node tools/expo-preview/start.mjs --lan
```

ターミナルのQRコードをAndroidのExpo Goで読み取ります。終了は `Ctrl+C` です。

起動時に別の一時プロジェクトを作り、Expo Go専用の入口と解決規則をそこに置きます。Play向けビルドは `apps/mobile` から起動するので、プレビュー用の入口やサンプルデータは配布用アプリの依存グラフに入りません。
