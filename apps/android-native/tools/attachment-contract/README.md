# Expo attachment archive contract

The fixture script runs Expo's existing TypeScript encoder, then compiles and tests the native Kotlin reader and writer on the JVM. It checks v1 imports, byte-for-byte v2 exports, Unicode IDs, checksum and length checks, transaction ID validation, and the four part limits. The check runs without an emulator or an Android application build.

From the repository root, pass the Expo integration branch's original format module, the SDK platform jar, the Gradle 9.5 distribution's `lib` directory, and an `org.json:json` jar. Node.js 22 and Java 17 or newer are required. The JSON jar is only used by the JVM check, since Android supplies its own implementation.

```bash
bash apps/android-native/tools/attachment-contract/run.sh \
  /path/to/expo-checkout/apps/mobile/src/lib/attachmentBackupFormat.ts \
  /path/to/android-sdk/platforms/android-36/android.jar \
  /path/to/gradle-9.5.0/lib \
  /path/to/json-20250517.jar
```

## Attachment output digest

The digest check needs neither an Expo checkout nor an Android build. It uses the Android SDK stubs to compile the compression source and exercises the output stream on the JVM.

```bash
gradle_lib=/path/to/gradle-9.5.0/lib
android_jar=/path/to/android-sdk/platforms/android-36/android.jar
stdlib=$(find "$gradle_lib" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)
digest_test_dir=$(mktemp -d)
trap 'rm -r -- "$digest_test_dir"' EXIT
attachment_source=apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp/attachments
java -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -jvm-target 17 -no-stdlib -no-reflect -classpath "$android_jar:$stdlib" -d "$digest_test_dir/classes" \
  "$attachment_source/AttachmentCompression.kt" apps/android-native/tools/attachment-contract/EncodingFixture.kt
java -Djava.io.tmpdir="$digest_test_dir" -cp "$digest_test_dir/classes:$stdlib" \
  com.disnana.manechan.nativeapp.attachments.EncodingFixtureKt
```
