import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';
import { fileURLToPath } from 'node:url';
import { getCategoryById } from '../../packages/core/src/data/categories';
import type { CategoryDef, Transaction } from '../../packages/core/src/types/finance';
import { computeMonthCashFlow } from '../../packages/core/src/utils/metrics';
import { createTransactionSearch, normalizeTransactionSearch } from '../../packages/core/src/utils/transactionSearch';

const [library, countArg] = process.argv.slice(2);
const count = Number(countArg ?? '10000');
assert(library && Number.isSafeInteger(count) && count > 0 && count <= 100_000,
  'Usage: bun tools/expo-rust-performance/compare-boundary.ts /path/to/libmane_finance.so [rowCount=10000]');
const kinds = { income: 1, expense: 2, transfer: 3 } as const;
const accounts: Record<string, string> = { wallet: '現金', bank: '銀行口座' };
const categories: CategoryDef[] = [{ id: 'fixture', name: 'サンプルカテゴリ', color: '#64748B', type: 'expense' }];
const rows = Array.from({ length: count }, (_, index): Transaction => {
  const month = String(index % 12 + 1).padStart(2, '0');
  const day = String(Math.floor(index / 12) % 28 + 1).padStart(2, '0');
  const type = index % 17 === 0 ? 'transfer' : index % 7 === 0 ? 'income' : 'expense';
  return {
    id: `tx-${index}`, date: `2026-${month}-${day}`, type, amount: index % 30_000 + 1,
    title: index % 19 === 0 ? `コーヒー領収書 ${index}` : `食料品明細 ${index}`,
    memo: index % 23 === 0 ? 'ＫＩＴＡ 新幹線🚄' : 'サンプル取引',
    counterparty: index % 29 === 0 ? 'コンビニ' : undefined,
    accountingSubject: index % 31 === 0 ? '交通費' : undefined,
    categoryId: 'fixture', accountId: index % 3 === 0 ? 'bank' : 'wallet',
    toAccountId: type === 'transfer' ? 'bank' : undefined,
    transferFee: type === 'transfer' ? 200 : undefined,
    platformTransferFee: type === 'transfer' && index % 11 === 0 ? 17 : undefined,
    fxConversionFee: type === 'transfer' && index % 13 === 0 ? 51 : undefined,
    advance: type === 'expense' && index % 41 === 0 ? { for: '合成' } : undefined,
    reimbursementOf: type === 'income' && index % 37 === 0 ? 'fixture-advance' : undefined,
  };
});

type Query = { term: string; kind?: Transaction['type']; month?: string; offset: number; limit: number };
const queries: Query[] = [
  { term: 'ｺｰﾋｰ', offset: 0, limit: 50 },
  { term: 'KITA', offset: 10, limit: 50 },
  { term: '🚄', offset: 0, limit: 50 },
  { term: 'コンビニ', kind: 'expense', month: '2026-06', offset: 0, limit: 50 },
  { term: '銀行口座', kind: 'transfer', offset: 0, limit: 50 },
  { term: 'サンプルカテゴリ', month: '2026-12', offset: 50, limit: 10 },
  { term: '交通費', offset: 0, limit: 50 },
  { term: '存在しない', offset: 0, limit: 50 },
];
const months = ['2026-01', '2026-06', '2026-12'];

function pack(direct = true) {
  // The host proof uses the Android core's MFI1 wire format. Resizing is geometrical,
  // and repeated date/category/account strings share bounded UTF-8 encodings per packet.
  let bytes = Buffer.alloc(count * 100 + 8);
  let cursor = 8;
  bytes.write('MFI1');
  bytes.writeUInt32BE(count, 4);
  const textCache = new Map<string, Buffer>();
  const empty = Buffer.alloc(0);
  function reserve(length: number) {
    if (cursor + length <= bytes.length) return;
    const grown = Buffer.alloc(Math.max(bytes.length * 2, cursor + length));
    bytes.copy(grown, 0, 0, cursor);
    bytes = grown;
  }
  function text(value: string | undefined, repeated = false) {
    const cached = repeated && value !== undefined ? textCache.get(value) : undefined;
    if (direct && !cached && !repeated && value) {
      const length = Buffer.byteLength(value);
      reserve(length + 4);
      bytes.writeUInt32BE(length, cursor);
      bytes.write(value, cursor + 4, length);
      cursor += length + 4;
      return;
    }
    const data = cached ?? (value ? Buffer.from(value) : empty);
    if (!cached && repeated && value && value.length <= 128 && textCache.size < 512) textCache.set(value, data);
    reserve(data.length + 4);
    bytes.writeUInt32BE(data.length, cursor);
    data.copy(bytes, cursor + 4);
    cursor += data.length + 4;
  }
  for (const row of rows) {
    reserve(34);
    bytes[cursor++] = kinds[row.type];
    bytes[cursor++] = (row.advance ? 1 : 0) | (row.reimbursementOf ? 2 : 0);
    for (const amount of [row.amount, row.transferFee, row.platformTransferFee, row.fxConversionFee]) {
      const value = amount ?? 0;
      assert(Number.isSafeInteger(value));
      if (direct) {
        // Both 32-bit halves are exactly representable for every safe signed JS integer.
        bytes.writeInt32BE(Math.floor(value / 0x100000000), cursor);
        bytes.writeUInt32BE(value >>> 0, cursor + 4);
      } else {
        bytes.writeBigInt64BE(BigInt(value), cursor);
      }
      cursor += 8;
    }
    text(row.date, true);
    text(row.title);
    text(row.memo);
    text(row.counterparty);
    text(row.accountingSubject);
    text(getCategoryById(row.categoryId, categories).name, true);
    text(accounts[row.accountId], true);
    text(row.toAccountId ? accounts[row.toAccountId] : undefined, true);
  }
  return bytes.subarray(0, cursor);
}

function createExpoBatch() {
  const search = createTransactionSearch(categories, accounts);
  const candidates = queries.map(({ kind, month }) =>
    !kind && !month ? rows : rows.filter((row) => (!kind || row.type === kind) && (!month || row.date.startsWith(month))));
  const ledger = { transactions: [...rows] };
  return () => ({
    flow: months.map((month) => computeMonthCashFlow(ledger, month)),
    search: queries.map(({ term, offset, limit }, index) =>
      search(candidates[index], normalizeTransactionSearch(term)).slice(offset, offset + limit)),
  });
}

function elapsed<T>(run: () => T) {
  const start = performance.now();
  const value = run();
  return { value, ms: performance.now() - start };
}

function median(values: number[]) {
  return values.sort((left, right) => left - right)[Math.floor(values.length / 2)];
}

const expected = createExpoBatch()();
const list = (values: readonly (number | string)[]) => `[${values.join(', ')}]`;
const specifications = [
  ...months.map((month, index) => {
    const flow = expected.flow[index];
    return ['flow', `${month}-01`, `${month}-28`, list([flow.income, flow.expense, flow.net])].join('\t');
  }),
  ...queries.map((query, index) =>
    ['search', query.term, query.kind ? kinds[query.kind] : 0,
      query.month ? `${query.month}-01` : '', query.month ? `${query.month}-28` : '',
      query.offset, query.limit, list(expected.search[index].map((row) => row.id.slice(3)))].join('\t')),
];
const jsCold = median(Array.from({ length: 11 }, () => elapsed(() => createExpoBatch()()).ms));
const expoBatch = createExpoBatch();
expoBatch();
const jsWarm = median(Array.from({ length: 11 }, () => elapsed(expoBatch).ms));
const packed = pack();
assert(packed.equals(pack(false)), 'The direct packet writer must produce the original bytes');
const directPacking: number[] = [];
const allocatingPacking: number[] = [];
for (let sample = 0; sample < 11; sample++) {
  if (sample % 2 === 0) directPacking.push(elapsed(pack).ms);
  allocatingPacking.push(elapsed(() => pack(false)).ms);
  if (sample % 2 !== 0) directPacking.push(elapsed(pack).ms);
}
const packingMs = median(directPacking);
const dir = mkdtempSync(join(tmpdir(), 'mane-rust-boundary-'));
try {
  const packet = join(dir, 'packet.bin');
  const specs = join(dir, 'queries.tsv');
  writeFileSync(packet, packed);
  writeFileSync(specs, specifications.join('\n') + '\n');
  const result = await promisify(execFile)('java', [fileURLToPath(new URL('./NativeCoreBridge.java', import.meta.url)),
    library, packet, specs], { encoding: 'utf8' });
  const native = JSON.parse(result.stdout);
  console.log(JSON.stringify({
    rows: count, packetBytes: packed.length, expoInitialBatchMedianMs: jsCold,
    expoRepeatedBatchMedianMs: jsWarm, jsPackingMedianMs: packingMs, jsAllocatingPackingMedianMs: median(allocatingPacking), ...native,
    estimatedFirstRustBatchMs: packingMs + native.jniBuildMedianMs + native.jniQueryBatchMedianMs,
  }, null, 2));
} finally {
  rmSync(dir, { recursive: true, force: true });
}
