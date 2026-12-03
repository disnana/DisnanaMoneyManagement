// TS 版コアの出力を「正解」として保存する。Rust 版はこの値と一致しなければならない。
// 実行: bun desktop/tools/gen-golden.ts
import { createInitialSeedData } from '../../packages/core/src/data/seedData';
import { computeAccountBalances } from '../../packages/core/src/store/finance';
import { computeMonthMetrics, computeMonthCashFlow, groupTransactionsByDate } from '../../packages/core/src/utils/metrics';
import { computeTaxSummary } from '../../packages/core/src/utils/tax';
import { computeCreditCardSummary, getBillingMonthForDate, getCycleRangeLabel, getBankCardWithdrawals } from '../../packages/core/src/utils/creditCard';
import { getLedgers, filterLedger, getLedgerTaxExemption } from '../../packages/core/src/utils/ledgers';
import { planSavings, assessPurchaseForMonth, estimatePurchaseJPY, comparePurchaseCash } from '../../packages/core/src/utils/planning';
import { installmentPlan, budgetOverview, monthsUntilAffordable, averageMonthlyNet } from '../../packages/core/src/utils/purchasePlan';
import { formatJPY, formatSignedJPY, formatShortDate, shiftMonth, buildTransactionsCsv, formatForeignCurrency } from '../../packages/core/src/utils/format';
import { createTransactionSearch } from '../../packages/core/src/utils/transactionSearch';
import { pendingAdvanceTotals } from '../../packages/core/src/utils/advances';
import { writeFileSync } from 'node:fs';

const month = '2026-12';
const state = createInitialSeedData(month);
const balances = computeAccountBalances(state);
const months = [shiftMonth(month, -2), shiftMonth(month, -1), month];
const out: any = { month, state, balances, months: {}, taxYears: {}, cards: {}, misc: {} };

for (const m of months) {
  const mm = computeMonthMetrics(state, m);
  out.months[m] = { ...mm, flow: computeMonthCashFlow(state, m), groups: groupTransactionsByDate(state.transactions.filter(t => t.date.startsWith(m))).map(g => ({ date: g.date, income: g.income, expense: g.expense, transfer: g.transfer, n: g.items.length })) };
}
for (const y of ['2025', '2026']) {
  out.taxYears[y] = computeTaxSummary(state.transactions.filter(t => t.date.slice(0, 4) === y));
}
for (const card of state.accounts.filter(a => a.type === 'credit')) {
  out.cards[card.id] = {};
  for (const m of months) {
    const s = computeCreditCardSummary(card, state.transactions, balances[card.id] ?? 0, m);
    const { card: _c, thisMonthTransactions, nextMonthTransactions, ...rest } = s;
    out.cards[card.id][m] = { ...rest, thisN: thisMonthTransactions.length, nextN: nextMonthTransactions.length };
  }
}
const ledgers = getLedgers(state);
out.misc.ledgers = ledgers.map(l => ({ id: l.id, txs: filterLedger(state, l.id).transactions.length, accts: filterLedger(state, l.id).accounts.length }));
out.misc.billing = [['2026-12-15', 15, 1], ['2026-12-16', 15, 1], ['2026-01-31', 31, 2], ['2026-02-10', 10, 1]].map(([d, c, o]: any) => getBillingMonthForDate(d, c, o));
out.misc.cycle = getCycleRangeLabel('2026-12', 15, 1);
out.misc.fmt = [formatJPY(1234567), formatJPY(-980), formatJPY(0.5), formatSignedJPY(1500, 'income'), formatSignedJPY(1500, 'expense'), formatShortDate('2026-12-03'), formatForeignCurrency(1234.5, 'USD')];
out.misc.install = [installmentPlan(100000, 12, 15), installmentPlan(100000, 3, 0), installmentPlan(0, 3, 0)];
out.misc.savings = planSavings({ id: 'g', title: 't', targetAmount: 300000, currentAmount: 120000, targetDate: '2026-12-31', monthlyContribution: 20000 }, '2026-06-15');
out.misc.afford = [monthsUntilAffordable(100, 50, 10), monthsUntilAffordable(100, 150, 0), monthsUntilAffordable(100, 50, 0)];
out.misc.avgNet = averageMonthlyNet(state, month, 3);
out.misc.budget = budgetOverview(state, month, null);
out.misc.csv = buildTransactionsCsv(state.transactions.slice(0, 8), Object.fromEntries(state.accounts.map(a => [a.id, a.name])), state.customCategories);
out.misc.foreign = estimatePurchaseJPY({ currency: 'USD', amount: 99.99, yenPerUnit: 152.3, feeJPY: 300 });
out.misc.cash = comparePurchaseCash(500000, 80000, 120000, 30000, { available: 40000, sameAccount: true });
const names = Object.fromEntries(state.accounts.map(a => [a.id, a.name]));
const search = createTransactionSearch(state.customCategories, names);
out.misc.search = ['食費', 'ａｍａｚｏｎ', 'カード', ''].map(q => ({ q, n: search(state.transactions, q.normalize('NFKC').toLocaleLowerCase()).length }));
out.misc.advances = pendingAdvanceTotals(state.transactions);
writeFileSync(new URL('../crates/dmm-core/tests/fixtures/golden.json', import.meta.url), JSON.stringify(out, null, 1));
console.log('ok', state.transactions.length, 'tx', state.accounts.length, 'accounts');
