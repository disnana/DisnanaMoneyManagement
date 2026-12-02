#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 2 ]; then
    printf 'Usage: %s /path/to/gradle/lib /path/to/json.jar\n' "$0" >&2
    exit 2
fi
contract_dir=$(cd -- "$(dirname -- "$0")" && pwd)
repo_dir=$(git -C "$contract_dir" rev-parse --show-toplevel)
gradle_libraries=$(realpath -- "$1")
json_jar=$(realpath -- "$2")
kotlin_stdlib=$(find "$gradle_libraries" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)
node_modules=$(realpath -- "${MANE_NODE_MODULES:-$repo_dir/node_modules}")
work=$(mktemp -d "${TMPDIR:-/tmp}/mane-tax-contract.XXXXXX")
trap 'rm -r -- "$work"' EXIT
mkdir "$work/reference"
git -C "$repo_dir" archive HEAD packages/core tsconfig.json vitest.config.ts package.json | tar -x -C "$work/reference"
ln -s "$node_modules" "$work/reference/node_modules"
cp "$contract_dir/reference.test.ts" "$work/reference/packages/core/src/utils/taxParityProbe.test.ts"
cp "$contract_dir/fixture.json" "$work/fixture.json"
(
    cd "$work/reference"
    MANE_TAX_PROBE="$work" node node_modules/vitest/vitest.mjs run --maxWorkers 1 packages/core/src/utils/taxParityProbe.test.ts
)

android_java="$repo_dir/apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp"
source="$android_java/flows/TaxAndAdvances.kt"
{
    cat <<'KT'
package com.disnana.manechan.nativeapp.flows

import com.disnana.manechan.nativeapp.data.FinanceDomain
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.StringWriter
import java.io.Writer
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
KT
    awk '
        /^private val incomeLabels/ { declarations=1 }
        /^@Composable/ { declarations=0 }
        /^private fun amount\(row: JSONObject\)/ { helpers=1 }
        declarations || helpers { print }
    ' "$source"
    cat "$contract_dir/NativeTaxFixture.kt"
} > "$work/NativeTaxProbe.kt"
java -Xmx300m -cp "$gradle_libraries/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -classpath "$kotlin_stdlib:$json_jar" -d "$work/classes" \
    "$android_java/data/FinanceDomain.kt" "$android_java/flows/CurrencyFormatting.kt" "$work/NativeTaxProbe.kt"
java -cp "$work/classes:$kotlin_stdlib:$json_jar" com.disnana.manechan.nativeapp.flows.NativeTaxProbeKt "$work"
