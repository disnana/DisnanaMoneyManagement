#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ $# != 1 || ! ${1-} =~ ^emulator-[0-9]+$ ]]; then
    echo "Usage: $0 emulator-5554" >&2
    exit 2
fi
serial=$1
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT to the existing Android SDK}}
sdk_tools="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-36/android.jar"
gradle_cache=${GRADLE_USER_HOME:-"$HOME/.gradle"}
if [[ -n ${MANE_AUTH_QA_GRADLE_LIB:-} ]]; then
    gradle_lib=$MANE_AUTH_QA_GRADLE_LIB
else
    gradle_libs=("$gradle_cache"/wrapper/dists/gradle-9.5.0-all/*/gradle-9.5.0/lib)
    gradle_lib=${gradle_libs[0]}
fi
javabin=${JAVA_HOME:+$JAVA_HOME/bin/}java
keytool=${JAVA_HOME:+$JAVA_HOME/bin/}keytool
kotlin_runtime=("$gradle_lib"/kotlin-stdlib-*.jar)
coroutines=("$gradle_lib"/kotlinx-coroutines-core-jvm-*.jar)
here=$(cd "$(dirname "$0")" && pwd)
native=$(cd "$here/../../../app/src/main/java/com/disnana/manechan/nativeapp" && pwd)
app=com.disnana.mane_chan.native.authqa
runner=com.disnana.manechan.nativeapp.auth.SessionStorageInstrumentation
adb=("$sdk/platform-tools/adb" -s "$serial")

[[ "$("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 29 ]]
[[ "$("${adb[@]}" shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
[[ "$("${adb[@]}" shell pm list packages "$app" | tr -d '\r')" != "package:$app" ]]
[[ -r "$platform" && -r ${kotlin_runtime[0]} && -r ${coroutines[0]} ]]

stage=$(mktemp -d)
installed=false
cleanup() {
    if [[ "$installed" == true ]]; then "${adb[@]}" uninstall "$app" >/dev/null || true; fi
    rm -r -- "$stage"
}
trap cleanup EXIT
mkdir "$stage/dex"

"$javabin" -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -classpath "${kotlin_runtime[0]}:${coroutines[0]}:$platform" -d "$stage/qa.jar" \
    "$native/proof/DeviceProof.kt" "$native"/auth/*.kt "$here/SessionStorageInstrumentation.kt"
if ! "$sdk_tools/d8" --min-api 29 --lib "$platform" --output "$stage/dex" \
    "$stage/qa.jar" "${kotlin_runtime[0]}" "${coroutines[0]}" > "$stage/d8.log" 2>&1; then
    tail -30 "$stage/d8.log" >&2
    exit 1
fi
"$sdk_tools/aapt2" link --manifest "$here/AndroidManifest.xml" -I "$platform" \
    --min-sdk-version 29 --target-sdk-version 29 -o "$stage/unsigned.apk"
zip -qj "$stage/unsigned.apk" "$stage/dex/"classes*.dex
"$sdk_tools/zipalign" -f 4 "$stage/unsigned.apk" "$stage/aligned.apk"
"$keytool" -genkeypair -noprompt -keystore "$stage/qa.p12" -storepass synthetic-authqa \
    -alias authqa -keyalg RSA -keysize 2048 -validity 1 -dname CN=AuthQA
"$sdk_tools/apksigner" sign --ks "$stage/qa.p12" --ks-pass pass:synthetic-authqa \
    --out "$stage/authqa.apk" "$stage/aligned.apk"
"$sdk_tools/apksigner" verify "$stage/authqa.apk"
[[ "$("$sdk_tools/aapt" dump permissions "$stage/authqa.apk")" == "package: $app" ]]

"${adb[@]}" install -t "$stage/authqa.apk"
installed=true
for step in save logout verify; do
    result=$(timeout 45s "${adb[@]}" shell am instrument -w -e stage "$step" "$app/$runner" | tr -d '\r')
    if [[ "$result" != *"INSTRUMENTATION_RESULT: mane_auth_qa=pass"* ||
        "$result" != *"INSTRUMENTATION_CODE: -1"* ]]; then
        printf 'Auth storage QA stage %s failed\n' "$step" >&2
        printf '%s\n' "$result" | sed -n 's/^INSTRUMENTATION_RESULT: mane_auth_qa=\(failed [a-z-]*\)$/\1/p' >&2
        exit 1
    fi
    "${adb[@]}" shell am force-stop "$app"
    printf 'PASS auth storage %s (API 29)\n' "$step"
done
