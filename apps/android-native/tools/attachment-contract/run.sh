#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 4 ]]; then
  echo 'Usage: run.sh EXPO_FORMAT_TS ANDROID_JAR GRADLE_LIB_DIR JSON_JAR' >&2
  exit 2
fi
mane_contract_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mane_source_dir="$mane_contract_dir/../../app/src/main/java/com/disnana/manechan/nativeapp/attachments"
mane_fixture_dir="$(mktemp -d)"
trap 'rm -r -- "$mane_fixture_dir"' EXIT
mane_stdlib="$(find "$3" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
if [[ -z $mane_stdlib ]]; then
  echo 'Kotlin standard library jar is missing from Gradle lib.' >&2
  exit 2
fi
node --experimental-strip-types "$mane_contract_dir/fixture.mjs" "$1" "$mane_fixture_dir"
java -cp "$3/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -jvm-target 17 -no-stdlib -no-reflect \
  -classpath "$4:$2:$mane_stdlib" \
  -d "$mane_fixture_dir/classes" \
  "$mane_source_dir/AttachmentCompression.kt" "$mane_source_dir/AttachmentBackupFormat.kt" \
  "$mane_source_dir/TransactionAttachmentStore.kt" "$mane_contract_dir/ArchiveFixture.kt"
java -cp "$mane_fixture_dir/classes:$4:$mane_stdlib" \
  com.disnana.manechan.nativeapp.attachments.ArchiveFixtureKt "$mane_fixture_dir"
