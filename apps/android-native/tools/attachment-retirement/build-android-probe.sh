#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 4 ]]; then
    printf '%s\n' 'Usage: build-android-probe.sh ANDROID_SDK GRADLE_LIB DEBUG_KEYSTORE OUTPUT_APK' >&2
    exit 2
fi
sdk=$(realpath "$1")
kotlin=$(realpath "$2")
key=$(realpath "$3")
output=$(realpath -m "$4")
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
src="$here/../../app/src/main/java/com/disnana/manechan/nativeapp"
build_tools="$sdk/build-tools/36.0.0"
android="$sdk/platforms/android-36/android.jar"
stdlib=("$kotlin"/kotlin-stdlib-*.jar)
coroutines=("$kotlin"/kotlinx-coroutines-core-jvm-*.jar)
test "${#stdlib[@]}" -eq 1 && test "${#coroutines[@]}" -eq 1
stage=$(mktemp -d)
trap 'rm -r -- "$stage"' EXIT
mkdir -p "$stage/dex"
java -Xmx256m -cp "$kotlin/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$android:${stdlib[0]}:${coroutines[0]}" \
    -d "$stage/probe.jar" "$src"/data/*.kt \
    "$src"/attachments/{AttachmentRetirement,RetiredAttachmentDirectory}.kt "$here/AndroidProbeActivity.kt"
"$build_tools/d8" --min-api 26 --lib "$android" --output "$stage/dex" "$stage/probe.jar" "${stdlib[0]}" "${coroutines[0]}"
"$build_tools/aapt2" link -I "$android" --manifest "$here/AndroidManifest.xml" -o "$stage/unaligned.apk"
(cd "$stage/dex" && zip -q "$stage/unaligned.apk" classes*.dex)
"$build_tools/zipalign" -f 4 "$stage/unaligned.apk" "$stage/aligned.apk"
"$build_tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
    --key-pass pass:android --out "$output" "$stage/aligned.apk"
"$build_tools/apksigner" verify "$output"
