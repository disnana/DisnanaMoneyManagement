# Android認証のオフライン契約

Expoの `androidAccount.ts` と `androidProof.ts` を基準に、Google IDトークンとIntegrityトークンから、5秒のチャレンジを使う署名付きログインを組み立てます。P-256の端末署名、本文のSHA-256、Integrity用の登録ハッシュは既存の `DeviceProof.kt` を使います。実験版の画面・Androidの認証SDK・実通信には接続していません。

ログイン応答の発行ノード、許可されたHTTPSオリジン、アクセストークンに含まれるセッションIDと期限を照合します。署名付きの `/v1/me` で同じトークンが受理され、応答のアカウントIDも一致した場合だけ、現在の空のセッション枠を条件に保存します。JWTから読んだ情報は照合に使います。トークン自体の検証は認証先の役割です。

```sh
cd apps/android-native
qa_dir=$(mktemp -d)
trap 'rm -r -- "$qa_dir"' EXIT
native=app/src/main/java/com/disnana/manechan/nativeapp
json=/path/to/json-20250107.jar
coroutines=/path/to/kotlinx-coroutines-core-jvm.jar
kotlinc -classpath "$json:$coroutines" \
  "$native/proof/DeviceProof.kt" "$native/auth/AndroidAdmission.kt" \
  "$native/auth/AndroidSessionLifecycle.kt" "$native/auth/EncryptedSessionStore.kt" \
  tools/auth-contract/*.kt -include-runtime -d "$qa_dir/admission.jar"
for fixture in AdmissionFixture SessionLifecycleFixture SessionStorageFixture; do
  java -cp "$qa_dir/admission.jar:$json:$coroutines" "com.disnana.manechan.nativeapp.auth.${fixture}Kt"
done
```

JDK 17以上で、一時的なP-256とEd25519の鍵を使って合成応答を検証します。16ケースに、入口・直接ノードでの正常な入場、アカウント選択の取消、送信後の中断、チャレンジ期限、異なるアカウントやセッションの拒否、別処理との保存競合を含みます。

## セッションの更新と終了

アクセストークンの有効期限まで10秒未満で更新します。認証済みリクエストが401で拒否された場合は、拒否されたときの保存世代を指定して更新できます。同時に複数の呼び出しがあっても、すでに更新されたセッションを再利用します。

直接ノードが必要な場合は、入口から候補を取得し、許可された発行ノードとHTTPSオリジンを照合します。更新先が通信を始める前に応答不能と確定した場合は、別の許可ノードを一度だけ試します。更新・ログアウトの送信後に結果が不明な場合は、その応答を待つ処理が失敗し、自動再送しません。更新結果のセッションIDとアカウントIDは以前と同じものを受理します。古い世代の応答でセッションを復元したり、新しいアカウントをログアウトしたりしないことを確認します。


## セッションの端末保存

Androidでは `noBackupFilesDir` に暗号化レコードを書きます。AES-256-GCM鍵はAndroid Keystoreに作成し、保存世代を含めて認証します。ファイルロックの内側で世代の照合と置き換えを行い、`AtomicFile` で書き込みます。ログアウトすると資格情報を含まない新しい世代を保存するため、終了前の応答からセッションが復活しません。レコードは64 KiBまでです。

JVMでは一時鍵と一時ファイルを使い、新しい保存インスタンスでの復元、異なる暗号文、改変・破損・鍵の消失、書き込み失敗、上下限、ログアウト後の旧世代、二者の同時保存を確認します。Android KeystoreとAtomicFileの端末試験はAPI 29で別途行います。

既存のAPI 29エミュレーターを機内モードにして、`apps/android-native` から `bash tools/auth-contract/android/run-api29.sh emulator-5554` を実行できます。Android SDK 36とビルドツール36.0.0、JDK、既存のGradle 9.5.0配布に含まれるKotlinコンパイラを使います。標準版やレシートQA版と別の `.authqa` に合成のセッションだけを書き込みます。保存・強制終了後の復元とログアウト・暗号文を改変したときの拒否を確認し、作ったAPK、テスト鍵、テスト用パッケージを片付けます。
