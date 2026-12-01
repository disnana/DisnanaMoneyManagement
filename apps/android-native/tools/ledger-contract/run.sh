#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 3 ]]; then
  echo 'Usage: run.sh EXPO_LEDGERS_TS GRADLE_LIB_DIR JSON_JAR' >&2
  exit 2
fi
contract_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
data="$contract_dir/../../app/src/main/java/com/disnana/manechan/nativeapp/data"
fixture=$(mktemp -d)
trap 'rm -rf -- "$fixture"' EXIT
stdlib="$(find "$2" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
test -n "$stdlib"
node --experimental-strip-types "$contract_dir/fixtures.mjs" "$1" "$fixture/formats.json"
java -Xmx256m -cp "$2/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -jvm-target 17 -no-stdlib -no-reflect -classpath "$3:$stdlib" \
  -d "$fixture/classes" "$data/FinanceDomain.kt" "$contract_dir/LedgerFixture.kt"
java -cp "$fixture/classes:$3:$stdlib" \
  com.disnana.manechan.nativeapp.data.LedgerFixtureKt "$fixture/formats.json"
