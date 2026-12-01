#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 2 ]]; then
  echo 'Usage: run.sh REPO GRADLE_LIB_DIR' >&2
  exit 2
fi
repo="$1"
gradle_lib="$2"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -r -- "$work"' EXIT
git -C "$repo" show f5aeeab:apps/mobile/src/ui/ReceiptImageEditor.tsx > "$work/Expo.tsx"
{
  awk '/^type Size =/ { it=1 } /^async function saveReceiptCopy/ { it=0 } it' "$work/Expo.tsx"
  cat <<'JS'
function fitFromEditor(preview, viewport) {
JS
  awk '/^    if \(!preview \|\| viewport.width <= handleSize/ { it=1 } /^  }, \[preview, viewport\]\);/ { it=0 } it' "$work/Expo.tsx"
  cat <<'JS'
}
export { cropPixels, scaledSize, fitFromEditor };
JS
} > "$work/Expo.mts"
node --experimental-strip-types --input-type=module - "$work/Expo.mts" > "$work/expected.tsv" <<'JS'
import { pathToFileURL } from 'node:url';
const { cropPixels, scaledSize, fitFromEditor } = await import(pathToFileURL(process.argv[2]));
function geometry(width, height, left, top, right, bottom, edge, area) {
  const crop = cropPixels({ left, top, right, bottom }, { width, height });
  const output = scaledSize(crop, edge, area);
  console.log(['geometry', width, height, left, top, right, bottom, edge, area,
    crop.originX, crop.originY, crop.width, crop.height, output.width, output.height].join('\t'));
}
function canvas(width, height, viewportWidth, viewportHeight) {
  const fit = fitFromEditor({ size: { width, height } }, { width: viewportWidth, height: viewportHeight });
  console.log(['canvas', width, height, viewportWidth, viewportHeight, fit.width, fit.height].join('\t'));
}
geometry(4096, 3071, 0, 0, 1, 1, 4096, 16_777_216);
geometry(3071, 4096, 0.217, 0.291, 0.93, 0.825, 2048, 647_255);
geometry(17, 7, 0.41, 0.26, 0.84, 0.67, 7, 20);
geometry(4096, 1, 0, 0, 1, 1, 4096, 32);
geometry(1, 4096, 0, 0, 1, 1, 4096, 1);
geometry(1, 1, .49, .21, .5, .22, 1280, 1);
geometry(4096, 4096, 1-Number.EPSILON, 1-Number.EPSILON, 1, 1, 4096, 1);
canvas(3024, 4032, 412, 500);
canvas(4032, 3024, 412, 220);
canvas(4096, 1, 320, 140);
canvas(1, 4096, 320, 140);
canvas(120, 120, 48, 192);
canvas(120, 120, 192, 47);
let state = 0x9AC434DD;
const next = () => ((state = (Math.imul(state, 1664525) + 1013904223) >>> 0) / 2 ** 32);
const between = (lo, hi) => lo + Math.floor(next() * (hi + 1 - lo));
for (let i = 0; i < 300; i++) {
  const loX = next() * 0.99;
  const loY = next() * 0.99;
  const hiX = loX + (1 - loX) * (0.001 + next() * 0.999);
  const hiY = loY + (1 - loY) * (0.001 + next() * 0.999);
  geometry(between(1, 4096), between(1, 4096), loX, loY, hiX, hiY, between(1, 4096), between(1, 16_777_216));
}
JS
stdlib="$(find "$gradle_lib" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
java -Xmx200m -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -jvm-target 17 -no-stdlib -no-reflect -classpath "$stdlib" -d "$work/classes" \
  "$repo/apps/android-native/app/src/main/java/com/disnana/manechan/nativeapp/receipt/ReceiptCropGeometry.kt" \
  "$here/ReceiptCropGeometryFixture.kt"
java -cp "$work/classes:$stdlib" \
  com.disnana.manechan.nativeapp.receipt.ReceiptCropGeometryFixtureKt "$work/expected.tsv"
