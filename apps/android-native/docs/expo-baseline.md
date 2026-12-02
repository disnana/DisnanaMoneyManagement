# Expo版の移植基準

対象は GitHub main の `f5aeeab7cd826ea83df28b011c8ef2b92d1c9834`。Expo SDK 58、React Native 0.88.1、Expo Router、共有 TypeScript コアで動く。アプリの収支・口座データは端末内に保存する。Android の Google ログインは任意で、AIレシートとクレジットの利用に使う。

現在の Android の application ID は `com.disnana.mane_chan`、versionCode は 10、versionName は 1.0.0。Android のランチャーエイリアスには `@string/launcher_app_name` の「マネちゃん」を使う。iOS の bundle ID は `com.disnana.moneymanagement`。参照元は `apps/mobile/app.json`、`app.config.ts`、`plugins/with-launcher-icons.js`。

## 画面と導線

ルートファイルは44個。このうち `_layout.tsx` はナビゲーション境界で、機能数とは別に数える。

| 入口 | 現行の画面と操作 | ソース |
|---|---|---|
| 起動 | ホームへ遷移。保存データを開く間は読み込み表示。アプリロック有効時は先に端末認証。ロックを有効にしてからバックグラウンドに5秒を超えていた場合もロックし、非アクティブ時は残高を覆う。データ読取エラーは再試行またはバックアップからの復元へ進む | `app/index.tsx`、`app/_layout.tsx`、`lib/appLock.ts`、`ui/LockGate.tsx`、`ui/FinanceRecovery.tsx` |
| 下部ナビゲーション | ホーム・取引・中央の＋・分析・口座。＋はタブの選択を変えずに記録画面を開く。別タブへのタブ押下は現在月を表示してから描画。Android の戻るはタブ履歴を使う | `app/(tabs)/_layout.tsx`、`ui/AddButton.tsx` |
| ホーム | グループと月を切り替える。月の収支、表示対象の口座別残高（最初の4口座と展開）、カード支払い、最近の取引を確認できる。現在の残高には未来日の取引を入れない。口座・取引へのショートカットあり | `app/(tabs)/home/index.tsx`、`ui/MonthScreen.tsx`、`lib/homeAssetVisibility.ts` |
| 取引 | 月別リストとカレンダーに切替。支出・収入・振替フィルタはリストに適用し、カレンダーは月内の取引を全件表示する。日別の金額と取引を表示。日本の祝日名と色を反映。取引のタップから編集。検索・レシートの入口はヘッダー | `app/(tabs)/transactions/index.tsx`、`ui/TransactionCalendar.tsx`、`ui/TxGroups.tsx`、`ui/TxRow.tsx` |
| 検索 | タイトル・メモ・取引先・勘定科目・カテゴリ・振替元と先の口座名を NFKC と大文字小文字を区別しない部分一致で検索。種類、家計グループ、期間（今月・先月・直近3か月・今年・日付指定等）で絞る。何も条件がない場合は入力を促す。結果は日付別の仮想化リストと編集導線 | `app/search.tsx`、`ui/TransactionSearchList.tsx`、`packages/core/src/utils/transactionSearch.ts` |
| ＋・収支記録 | 支出・収入・振替。金額、日付、口座、カテゴリ、タイトル、メモ、グループ。対応取引はポイント充当。事業取引は按分、勘定科目、取引先、所得区分、源泉徴収。立て替え、カード支払い用プリセット、AIレシートの一括・品目編集を起点にできる | `app/add.tsx`、`ui/TransactionForm.tsx`、`ui/TransactionDatePicker.tsx`、`lib/useFinanceSubmit.ts` |
| 分析 | 月と家計グループに応じた収支・推移・円グラフ・カテゴリ内訳。収入と支出を切り替え、カテゴリ内の取引へ遷移。カテゴリ並べ替えは「元に戻す」で開始時の順序を復元 | `app/(tabs)/analytics/{index,category}.tsx`、`ui/{AnalyticsMonthCard,MonthlyTrend,PieChart}.tsx` |
| 口座 | 口座・カードを分けた一覧、グループ選択と並べ替え、口座追加とカード追加。口座詳細に残高・履歴・家計グループ、カードは引落口座、請求月、支払い状態、カード支出を記録する導線 | `app/(tabs)/accounts/{index,[id],account,card,billing}.tsx`、`ui/{AccountSummaryRow,CreditPaymentCard}.tsx` |
| 予算・計画 | 月・グループごとのカテゴリ予算、利用額と残り、貯金目標、購入候補。候補の予算・口座残高への影響、支払方法、分割払いの試算。予定へ確定、再調整、候補に戻す、購入記録へ連動 | `app/{planning,budget-editor,purchase-editor,purchase-compare,purchase-confirm}.tsx`、`app/planning/savings-editor.tsx`、`ui/{SavingsGoals,PlanningSummary,PurchaseInsights,PurchaseCashPreview}.tsx` |
| カテゴリ | 名前・アイコン・色・メモ等の編集と詳細、表示有無、順序。削除を実行する前は中央の確認ダイアログ。既存の取引や分類参照を残すケースをコアで照合する | `app/{categories,category-detail,category-editor}.tsx`、`lib/categoryIcons.ts`、`ui/{ReorderList,DeleteDialog}.tsx` |
| 家計グループ | 個人・家庭・事業のグループ。作成・編集・並べ替え、アイコンと色、口座や取引への割当。削除は参照がある場合の扱いを確認 | `app/settings/ledgers.tsx`、`ui/{LedgerPill,LedgerPicker}.tsx`、`lib/ledgerAppearance.ts`、`packages/core/src/utils/ledgers.ts` |
| 立て替え | 回収待ちの合計と明細。相手ごとの表示。明細から回収記録を作成し、元取引と紐付けを保つ | `app/settings/advances.tsx`、`packages/core/src/utils/advances.ts` |
| 確定申告の準備 | 年度ごとの事業・雑所得、按分後の経費、源泉徴収、勘定科目、所得区分。グループごとの控除設定と設定継承、対象年取引のCSV書き出し | `app/settings/tax.tsx`、`packages/core/src/utils/tax.ts` |
| データ管理 | JSONバックアップの書き出し・復元、Monemy UTF-8 CSVの追加取り込み、Android自動バックアップ設定、サンプルデータへの置換、初期化。置換・初期化の確認に口座・取引件数を表示 | `app/settings/data.tsx`、`ui/{LocalFinanceBackup,MonemyImport,DeleteDialog}.tsx` |
| 設定 | アカウント、モーションを抑える、操作時の振動、アプリロック、使い方、カテゴリ・グループ・精算、データ管理、テーマ、アプリアイコン、バージョン・ビルドコミット、公式情報 | `app/settings/{index,_layout}.tsx`、`ui/SettingsSwitchRow.tsx` |
| 使い方 | 空の取引かつ未完了の案内をホーム起点で初回表示。閉じたら既読を保存し、設定からは再表示できる。目的別の案内と画像の拡大。ライト・ダークに対応したアプリ実画面のアセットを使う | `ui/GettingStarted.tsx`、`app/settings/{guide,guide-topic,guide-image}.tsx`、`assets/start-guide/` |

表の `app/`、`ui/`、`lib/` は `apps/mobile/src/` 内の相対パス。

## 金額・保存の互換性

- `packages/core/src/store/finance.ts` の残高は初期残高から全取引を反映する。デビットの収入・支出は有効な引落銀行口座に反映。収入の入金は源泉徴収を差し引く。支出はコアの実出金額。振替元は実出金と手数料を引き、振替先は振替額を加える。同じ通貨やJPY表示に見えてもカード・振替・税の計算規則を共通化し過ぎない。
- 月間収支、資産、口座残高、カード未払いはそれぞれ表示目的が異なる。月・グループと日時境界、ポイント充当、振替手数料、将来日付、カード締めの扱いは `utils/{metrics,creditCard,ledgers}.ts` と表示側 `lib/currentBalances.ts` の組合せで照合する。
- カードには締め日、引落日、翌月・翌々月払い、警告日数、請求確定額、上限、引落口座がある。月末の日付補正と前払・明示請求月に対応する。ポイント付きカード支払いは振替元の出金だけを減らす。購入額とカードへの入金・請求配分の計算を区別する。
- 口座の種別は銀行、決済サービス、外貨口座、クレジット、デビット、現金、電子マネー、投資。通貨はJPY・USD・EUR・GBP・AUD。
- `Transaction` は日付と整数円のほか、外貨・換算・決済手数料・一括入金の情報、事業・源泉、立て替え回収リンク、CSVの取り込み元指紋を保持する。古いバックアップではオプション項目が欠けている。既定値の決定は `packages/core/src/store/financeState.ts` が基準。
- Android の `dmm-finance.db` はスキーマバージョン1。非取引のJSON `finance_snapshot` と、日付・グループ・口座・振替先・位置を持つ `finance_transactions` からなる。既存行を壊さない差分更新、索引、トランザクション、同日内の表示順、他接続からの更新と破損検知がある。新規の空DBからだけ旧KVの読み込みを試みる。読み込みに失敗した既存ファイルを空で上書きしない。
- バックアップは `packages/core/src/store/financeBackup.ts` と `ui/LocalFinanceBackup.tsx` を境界にする。復元は形式と件数を読んでから確認する。AndroidのOSバックアップはアプリのスイッチがオフのとき送らない。オン時のXMLは `files/SQLite/` をディレクトリ単位で含める。現行のAI解析ローカル保存も同じSQLite KVを使うため、家計DBだけの許可リストとはいえない。移植では家計データと端末内取得結果・設定・認証の各バックアップ境界を定義し、アーカイブ内容を実機で検査する。Googleログインを家計同期の条件にしない。
- Monemy CSVはUTF-8、整数円の収入・支出を既存データに追加する。口座列がなく、ユーザーが明示した1口座に取り込む。指紋は取り込み先口座と行の内容・件数を考慮し、同一口座への再取り込みを抑止する。振替・返金の意味を入力から作らない。SMBC・PayPay銀行・楽天カードの専用インポータは基準SHAのモバイル画面・コアには確認できない。

定期項目は `recurringItems` と `recurringId` として保存され、共有コアに追加・削除・同月の重複記録防止がある。基準SHAのモバイルのルートとUIコンポーネントに定期項目を管理する入口は見当たらない。画面の同等性と、旧データのフィールド保持を別々に検証する。

データと実装の参照元は `packages/core/src/{types/finance,store/finance,store/financeDatabase,store/financeState,utils/monemyImport}.ts` と `apps/mobile/src/lib/financeStorage.ts`。

## Androidの固有機能

| 機能 | 現行の成立条件と動作 | 移植の境界 |
|---|---|---|
| Googleアカウント | Androidの `DeviceProof` ネイティブモジュールとビルド設定に認証先・Googleクライアント・Play Integrityプロジェクトがある。Credential Manager、Google ID、Play Integrityを使う。端末鍵と操作の署名をバックエンドで照合する | Kotlinの既存実装を契約の根拠にする。ログイン、復元、更新、担当ノード割当・切替、ログアウト。Googleアカウントの確認と家計帳の表示を独立させる |
| アカウント詳細 | サインイン後にIDと担当ノード表示、個別コピー、再読み込み、CR残高・期限・履歴、ログアウト。コピーはAndroidの機微データ指定、TalkBack向け完了通知。公式ショップへの購入リンクは設定画面の購入案内と独立 | `app/settings/account.tsx`、`ui/CreditHistoryPanel.tsx`、`lib/{androidAccount,creditHistory}.ts` |
| CR履歴 | 利用可能なロットと期限、失効を含む履歴、ページ送り。日付は日本時間。現在表示中のアカウントとの一致と同じ履歴スナップショットを維持 | `CreditHistoryPanel` と `androidAccount` のページ境界、再読み込みと失敗時の表示 |
| AIレシート入口 | 取引ヘッダーと記録画面の該当入口。サインイン・論理アカウントID確認後に受付画面を使える。ホームや家計手入力の閲覧はログイン不要 | `app/(tabs)/transactions/index.tsx`、`app/add.tsx`、`ReceiptFlowProvider` |
| レシート撮影・編集 | カメラ・端末の写真・ファイル。編集画面で角と枠を調整し、枠のリセット、撮り直し・選び直し、範囲確定が可能。ページを別書類や同じ書類に分け、送信前の拡大表示、順番、除外を確認。サーバー提示の枚数・容量・画素条件に従う | `ui/ReceiptImageEditor.tsx`、`lib/receiptDraftFiles.ts`、`with-optional-receipt-camera.js` |
| レシート受付 | 下書き → 送信確認 → 受付状況 → 書類ごとの結果。通常・おまかせ・一括のうち、サーバーが提示するモードを表示。料金バージョンと全ページの上限CRを確定前に確認。重複送信防止と、結果不明時の同一受付ID照会 | `app/receipt-review/{index,confirm,results,history,document}.tsx`、`ui/ReceiptFlow.tsx`、`lib/{androidProof,androidReceiptClient}.ts` |
| レシート受信・復元 | アプリが前面にある時、復元済みのアカウントで保留受付を照会する。ダウンロード済みの結果はアカウントごとにSQLiteへ保存し、オフラインからも確認できる。サーバーの期限切れ状態でローカル書類を上書きしない。ローカル削除と既に登録した取引は別 | `app/_layout.tsx`、`lib/receiptLocalResults.ts` |
| 結果から収支記録 | 店舗単位または商品単位を選び、品名・金額の修正、品目除外、手動の口座とカテゴリ選択、確認後に登録。解析で推定された支払情報は表示し、口座の自動選択は基準SHAの将来メモにある | `ui/ReceiptExpenseReview.tsx`、`lib/receiptImport.ts`、`app/add.tsx` |
| 通信診断 | アカウントのAIレシート欄に診断スイッチ。OFFでは送信前テスト・ログ操作を非表示。ONで画像を送信せず通信をテスト、現在の記録を共有・消去。設定は保存し、ログはアプリ再起動で消える | `ui/ReceiptDiagnosticsPanel.tsx`、`lib/receiptDiagnostics.ts` |
| アプリアイコン | 3種のキャラクター表情とライト・ダークの組合せ、クラシック。自動と固定を切り替え、自動は端末の明暗に従い同種の絵柄を保つ | `app/settings/app-icon.tsx`、`lib/launcherIcons.ts`、`modules/launcher-icons`、`assets/launcher-icons/catalog.json` |
| 自動バックアップ・ビルド表示 | `FinanceBackup` モジュールがある時にOSバックアップの許可を管理。対象パスは上記の保存互換を参照。`ManeBuildInfo` のAndroidビルドコミットを設定に表示 | `modules/{finance-backup,build-info}`、`plugins/{with-finance-backup,with-android-build-commit}.js` |

### Androidの通信契約

初回の `POST /auth/google` と担当切替の `POST /auth/node` は設定済みの入口を使う。担当ノードの `/auth/challenge` と端末署名を通して、更新・ログアウト、`GET /v1/me`、`GET /v1/credits`、`POST /v1/credits/history` を呼ぶ。レシートの設定は `GET /v1/ai/receipt-config`、受付と状態照会は `POST`／`GET /v1/ai/receipt-jobs/{id}`。受付と照会を同じ方式で再送しない。端末鍵はAndroid Keystore、セッションは既存ネイティブの暗号化保存が契約の基準。参照元は `lib/{androidAccount,androidProof,androidReceiptClient}.ts`、`modules/device-proof`。

## デザインとアセット

- Androidのパレットは `lib/theme.ts`。ライトは背景 `#F3F7F6`、カード `#FFFFFF`、アクセント `#0F766E`。ダークは背景 `#0E1413`、カード `#1D2724`、アクセント `#5EEAD4`。ノーマル行64dp、コンパクト行52dp、カード角20dp。通常文字・補助文字・アウトラインのトークンを共有し、ダークでの区切りと選択状態を保持する。
- iOSには `theme.ios.ts`、`StackLayout.ios.tsx`、`KeyboardDone.ios.tsx` がある。色と余白のAndroid側検証にはAndroid資産を使う。自動／ライト／ダークと動作軽減・操作時の振動は永続化する。
- アクションは文字または説明付きアイコン、行の通常・選択・押下・無効状態、スクリーンリーダーのラベルを持つ。カテゴリ・口座・グループの識別には色とアイコンを併用する。中央ダイアログと外側タップで閉じる操作は `ui/DeleteDialog.tsx` を基準にする。
- 設定から戻るAndroidの画面は背景を不透明に保ち、下の画面を接続したままにする。直接開いた設定を戻るときは口座へ戻る。システムバーとキーボードのinset、戻るジェスチャーを検証する。
- キャラクター画像は `assets/launcher-icons` の3表情×2色とアダプティブ用前景、起動はAndroidの明暗別のスマイル画像。アプリ内ガイドは `assets/start-guide` の20枚、取引、検索、分析、カード、計画、貯金、カテゴリ・グループ、設定、振動、データ管理の各ライト／ダーク。 `assets/images` にクラシック・白黒アダプティブ・Web用の資産がある。
- AndroidアイコンはExpo SymbolsのAndroid側でMaterial Symbolsを指定する。画面の動作を調べるときは `ui/{HeaderAction,kit,CardSurface,MonthScreen,FormScrollView.android,AndroidKeyboardProvider.android}.tsx` を実装と見比べる。画面の情報階層、選択位置と機能、数値の意味を比較する。

基準SHAの後に作成された取引添付・テンプレート・銀行CSVなどの試験worktreeは、この一覧の実装済み項目に含めていない。
