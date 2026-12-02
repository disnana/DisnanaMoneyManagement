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
  tools/auth-contract/AdmissionFixture.kt -include-runtime -d "$qa_dir/admission.jar"
java -cp "$qa_dir/admission.jar:$json:$coroutines" com.disnana.manechan.nativeapp.auth.AdmissionFixtureKt
```

JDK 17以上で、一時的なP-256とEd25519の鍵を使って合成応答を検証します。16ケースに、入口・直接ノードでの正常な入場、アカウント選択の取消、送信後の中断、チャレンジ期限、異なるアカウントやセッションの拒否、別処理との保存競合を含みます。
