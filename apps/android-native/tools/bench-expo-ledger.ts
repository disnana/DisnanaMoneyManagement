import assert from 'node:assert/strict';
import { arch, cpus, platform } from 'node:os';
import type { CategoryDef, Transaction } from '../../../packages/core/src/types/finance';
import { computeMonthCashFlow } from '../../../packages/core/src/utils/metrics';
import { createTransactionSearch, normalizeTransactionSearch } from '../../../packages/core/src/utils/transactionSearch';

// Keep these fixture rules paired with ../rust/examples/large_ledger.rs.
const rowCount = Number(process.argv[2] ?? '100000');
assert(Number.isSafeInteger(rowCount) && rowCount > 0, 'Row count must be a positive integer');
const rows = Array.from({ length: rowCount }, (_, index): Transaction => ({
  id: `tx-${index}`,
  date: `2026-${String(index % 12 + 1).padStart(2, '0')}-01`,
  type: index % 3 === 0 ? 'income' : 'expense',
  amount: index % 30_000 + 1,
  title: index % 101 === 0 ? `コーヒー領収書 ${index}` : `スーパーマーケット明細 ${index}`,
  memo: '月次の取引',
  counterparty: '',
  accountingSubject: '',
  categoryId: 'fixture',
  accountId: 'fixture-bank',
  advance: index % 83 === 0 ? { for: '合成' } : undefined,
  reimbursementOf: index % 109 === 0 ? 'fixture-advance' : undefined,
}));
const categories: CategoryDef[] = [{ id: 'fixture', name: 'サンプルカテゴリ', color: '#64748B', type: 'expense' }];
const accounts = { 'fixture-bank': '銀行口座' };
const query = 'ｺｰﾋｰ';
const resetQuery = '未登録の合成検索語';
const month = '2026-06';
const samples = 11;
const cacheBatch = 100_000;

function measure<T>(operation: () => T) {
  const start = performance.now();
  const result = operation();
  return { result, elapsedMs: performance.now() - start };
}

function median(values: number[]) {
  return values.sort((left, right) => left - right)[Math.floor(values.length / 2)];
}

function meanCacheLookupMs<T>(getValue: () => T, expected: T) {
  let mismatches = 0;
  const batch = measure(() => {
    for (let index = 0; index < cacheBatch; index += 1) {
      if (getValue() !== expected) mismatches += 1;
    }
  });
  assert.equal(mismatches, 0, 'Cache lookups must return the same array or aggregate');
  return batch.elapsedMs / cacheBatch;
}

// Creating an Expo search prepares the closure and caches, but does not visit ledger rows.
const setup = measure(() => createTransactionSearch(categories, accounts));
const search = setup.result;
const executeSearch = () => search(rows, normalizeTransactionSearch(query));
const firstSearch = measure(executeSearch);
assert.equal(firstSearch.result.length, Math.ceil(rowCount / 101));
firstSearch.result.forEach((row, index) => assert.equal(row.id, `tx-${index * 101}`));

const warmSearchMs = median(Array.from({ length: samples }, () => {
  // The cache holds only the last query per array. A non-substring query resets it
  // without dropping the category/account name caches. Reset work is outside timing.
  assert.equal(search(rows, resetQuery).length, 0);
  return measure(executeSearch).elapsedMs;
}));
const cachedMatches = executeSearch();
const cachedSearchMs = median(Array.from({ length: samples }, () =>
  meanCacheLookupMs(executeSearch, cachedMatches)));

const state = { transactions: rows };
const monthFlow = () => computeMonthCashFlow(state, month);
const firstMonth = measure(monthFlow);
const rangeRows = rows.filter((row) => row.date.startsWith(month));
const expectedIncome = rangeRows.filter((row) => row.type === 'income' && !row.reimbursementOf)
  .reduce((total, row) => total + row.amount, 0);
const expectedExpense = rangeRows.filter((row) => row.type === 'expense' && !row.advance)
  .reduce((total, row) => total + row.amount, 0);
assert.deepEqual(firstMonth.result, {
  income: expectedIncome, expense: expectedExpense, net: expectedIncome - expectedExpense,
});
const cachedMonthMs = median(Array.from({ length: samples }, () =>
  meanCacheLookupMs(monthFlow, firstMonth.result)));

console.log(`runtime=bun ${Bun.version}, platform=${platform()} ${arch()}, cpu=${cpus()[0]?.model ?? 'unknown'}`);
console.log(`rows=${rowCount} matching_rows=${firstSearch.result.length}`);
console.log(`month=${month} income=${firstMonth.result.income} expense=${firstMonth.result.expense} net=${firstMonth.result.net}`);
console.log(`search_factory_ms=${setup.elapsedMs.toFixed(3)}`);
console.log(`first_full_search_ms=${firstSearch.elapsedMs.toFixed(3)}`);
console.log(`warm_full_search_median_ms=${warmSearchMs.toFixed(3)}`);
console.log(`identical_query_cache_hit_median_us=${(cachedSearchMs * 1000).toFixed(3)}`);
console.log(`first_month_flow_with_index_ms=${firstMonth.elapsedMs.toFixed(3)}`);
console.log(`identical_month_cache_hit_median_us=${(cachedMonthMs * 1000).toFixed(3)}`);
