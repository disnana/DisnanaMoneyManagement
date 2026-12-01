#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 2 ]]; then
  printf 'Usage: run.sh REPO GRADLE_LIB_DIR\n' >&2
  exit 2
fi
repo="$1"
gradle_lib="$2"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work=$(mktemp -d)
trap 'rm -r -- "$work"' EXIT
src=apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp/receipt
geometry="$repo/$src/ReceiptCropGeometry.kt"
git -C "$repo" show f5aeeab:apps/mobile/src/ui/ReceiptImageEditor.tsx > "$work/Expo.tsx"
{
  printf '%s\n' 'type Size = { width: number; height: number };' 'type Crop = { left: number; top: number; right: number; bottom: number };'
  awk '/^type Corner =/ {print} /^const clamp =/ { emit=1 } /^function CropHandle/ { emit=0 } emit' "$work/Expo.tsx"
  printf '%s\n' 'export { moveCorner };'
} > "$work/Expo.mts"
node --experimental-strip-types --input-type=module - "$work/Expo.mts" > "$work/expected.tsv" <<'JS'
import { pathToFileURL } from 'node:url';
const { moveCorner } = await import(pathToFileURL(process.argv[2]));
const corners = [
  ['TopLeft', 'left', 'top'], ['TopRight', 'right', 'top'],
  ['BottomLeft', 'left', 'bottom'], ['BottomRight', 'right', 'bottom'],
];
const frames = [[0, 0, 1, 1], [0.13, 0.14, 0.91, 0.83], [0.22, 0.27, 0.58, 0.68]];
const canvases = [[280, 440], [460, 170], [0.75, 210], [210, 0.75], [180, 192]];
const deltas = [[0, 0], [0.08, -0.05], [0.04, 0], [0, 0.04], [-0.9, 0.9], [0.9, -0.9]];
for (const [name, x, y] of corners) for (const [left, top, right, bottom] of frames) {
  for (const [width, height] of canvases) for (const [dx, dy] of deltas) {
    const expected = moveCorner({left, top, right, bottom}, {x, y}, dx, dy, {width, height});
    console.log([name, left, top, right, bottom, dx, dy, width, height,
      expected.left, expected.top, expected.right, expected.bottom].join('\t'));
  }
}
JS
stdlib="$(find "$gradle_lib" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
java -Xmx210m -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -jvm-target 17 -no-stdlib -no-reflect -classpath "$stdlib" -d "$work/classes" \
  "$geometry" "$repo/$src/ReceiptCropAdjustment.kt" "$here/ReceiptCropAdjustmentFixture.kt"
java -cp "$work/classes:$stdlib" com.disnana.manechan.nativeapp.receipt.ReceiptCropAdjustmentFixtureKt "$work/expected.tsv"
