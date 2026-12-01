#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 4 ]]; then
    echo 'Usage: run.sh REPO ANDROID_JAR GRADLE_LIB_DIR JSON_JAR' >&2
    exit 2
fi
repo="$1"
sdk="$2"
gradle_lib="$3"
json="$4"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -r -- "$work"' EXIT
native=apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp
stdlib="$(find "$gradle_lib" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
test -n "$stdlib"
java -Xmx256m -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -classpath "$sdk:$json:$stdlib" \
    -d "$work/classes" "$repo/$native/receipt"/{ReceiptClient,ReceiptJson,ReceiptModels}.kt \
    "$repo/$native/attachments/AttachmentCompression.kt" \
    "$repo/$native/receipt"/{ReceiptMedia,ReceiptCropMedia,ReceiptCropGeometry}.kt "$here/BoundedBytesFixture.kt"
java -cp "$work/classes:$stdlib" com.disnana.manechan.nativeapp.receipt.BoundedBytesFixtureKt
