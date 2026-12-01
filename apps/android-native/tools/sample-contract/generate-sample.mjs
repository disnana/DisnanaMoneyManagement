import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [root, typescript, destination] = process.argv.slice(2);
if (!root || !typescript || !destination) {
  throw new Error('Usage: node generate-sample.mjs REPO_ROOT TYPESCRIPT_JS OUTPUT_FILE');
}
const { default: ts } = await import(pathToFileURL(path.resolve(typescript)).href);
const modules = new Map();
function load(file) {
  if (modules.has(file)) return modules.get(file).exports;
  const source = fs.readFileSync(file, 'utf8');
  const compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const module = { exports: {} };
  modules.set(file, module);
  new Function('require', 'module', 'exports', compiled)(
    ref => load(path.resolve(path.dirname(file), `${ref}.ts`)), module, module.exports,
  );
  return module.exports;
}
const seed = load(path.resolve(root, 'packages/core/src/data/seedData.ts')).createInitialSeedData;
const keys = new Set(['date', 'month', 'plannedDate', 'targetDate', 'targetBillingMonth']);
function transformDates(value, transform, key) {
  if (Array.isArray(value)) return value.map(entry => transformDates(entry, transform));
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([name, entry]) => [name, transformDates(entry, transform, name)]));
  }
  return keys.has(key) && typeof value === 'string' ? transform(value) : value;
}
const template = transformDates(seed('2000-01'), value => {
  const date = /^(\d{4})-(\d{2})(-\d{2})?$/.exec(value);
  if (!date) throw new Error(`Unexpected sample date ${value}`);
  return `@${(Number(date[1]) - 2000) * 12 + Number(date[2]) - 1}${date[3] ?? ''}`;
});
for (const month of ['2024-02', '2026-12', '2027-01', '2030-06']) {
  const expanded = transformDates(template, value => {
    const offset = /^@(-?\d+)(-\d{2})?$/.exec(value);
    if (!offset) throw new Error(`Unexpected sample date offset ${value}`);
    const base = Number(month.slice(0, 4)) * 12 + Number(month.slice(5)) - 1;
    const next = base + Number(offset[1]);
    return `${Math.floor(next / 12)}-${String(next % 12 + 1).padStart(2, '0')}${offset[2] ?? ''}`;
  });
  assert.deepEqual(expanded, seed(month), `Mismatch for ${month}`);
}
fs.writeFileSync(destination, `${JSON.stringify(template)}\n`);
console.log(`Expo sample date expansion matched 4 months; ${template.accounts.length} accounts, ${template.transactions.length} transactions`);
