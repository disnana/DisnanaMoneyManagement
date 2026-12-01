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
