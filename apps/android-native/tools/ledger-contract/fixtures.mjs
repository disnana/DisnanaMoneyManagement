import { writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const { getLedgers, getOrderedLedgers, removeLedger } = await import(pathToFileURL(resolve(process.argv[2])));
const expense = (id, accountId, extra = {}) => ({
  id, accountId, title: id, date: '2026-12-01', type: 'expense', amount: 50, categoryId: 'food', ...extra,
});
const groups = [
  { id: 'home', name: '家庭', kind: 'household', taxExemptions: { 2024: 321 } },
  { id: 'work', name: '事業', kind: 'business', icon: 'briefcase', taxExemptions: { 2026: 0 }, future: 'work-field' },
  { id: 'ind', name: '個人', kind: 'personal' },
  { id: 'other-home', name: '家庭2', kind: 'household', color: '#354f53' },
];
const custom = {
  ledgers: groups,
  ledgerOrder: ['home', 'work', 'missing', 'other-home'],
  accounts: [
    { id: 'wallet', name: '財布', type: 'cash', initialBalance: 100 },
    { id: 'bank', name: '銀行', type: 'bank', initialBalance: 200, usageScope: 'household', future: { a: true } },
    { id: 'dangling-bank', name: '銀行2', type: 'bank', initialBalance: 300, usageScope: 'household', ledgerId: 'missing' },
    { id: 'sticky', name: '銀行3', type: 'bank', initialBalance: 300, ledgerId: 'other-home' },
  ],
  transactions: [
    expense('implicit-home', 'bank'),
    expense('fallback-household', 'dangling-bank', { ledgerId: 'unknown' }),
    expense('business-override', 'bank', { scope: 'business', businessRatio: 65, withholdingTax: 2 }),
    expense('explicit-overrides-business', 'bank', { scope: 'business', ledgerId: 'home', transferFee: 9 }),
    expense('orphan-fallback', 'removed-account'),
    expense('orphan-business', 'removed-account', { scope: 'business' }),
    expense('sticky', 'sticky'),
    expense('transfer-source-is-owner', 'bank', { type: 'transfer', toAccountId: 'sticky', foreignGrossAmount: 12 }),
  ],
  budgets: [
    { categoryId: 'food', ledgerId: 'home', monthlyLimit: 100, sourceFlag: 1 },
    { categoryId: 'food', ledgerId: 'ind', monthlyLimit: 250, destinationFlag: true },
    { categoryId: 'food', ledgerId: 'ind', monthlyLimit: 400, destinationSide: 'last' },
    { categoryId: 'food', ledgerId: 'home', monthlyLimit: 350, sourceFlag: 2 },
    { categoryId: 'food', monthlyLimit: 600 },
    { categoryId: 'daily', ledgerId: 'home', monthlyLimit: 300 },
    { categoryId: 'food', ledgerId: 'work', monthlyLimit: 900 },
  ],
  savingsGoals: [
    { id: 'home-goal', title: '目標', targetAmount: 800, currentAmount: 200, ledgerId: 'home' },
    { id: 'common-goal', title: '共通', targetAmount: 800, currentAmount: 200 },
  ],
  purchaseCandidates: [
    { id: 'purchase', title: '購入', categoryId: 'daily', amount: 150, month: '2026-12', ledgerId: 'home', extras: ['preserve'] },
  ],
  customCategories: [{ id: 'custom_new', name: '新規', type: 'expense', color: '#123456', ledgerId: 'home' }],
  recurringItems: [{ id: 'monthly', title: '毎月', type: 'expense', amount: 50, dayOfMonth: 3, ledgerId: 'home' }],
  appFwd: { version: 12, unknown: ['retain'] },
};
const implicit = {
  accounts: [{ id: 'bank', name: '銀行', type: 'bank', usageScope: 'household', initialBalance: 10000 }],
  transactions: [
    expense('groceries', 'bank', { amount: 1000 }),
    expense('equipment', 'bank', { amount: 2000, scope: 'business', businessRatio: 50 }),
  ],
  budgets: [], savingsGoals: [], recurringItems: [],
};
const singleton = { ...implicit, ledgers: [{ id: 'only', name: '唯一', kind: 'personal' }] };
const cases = [];
const remove = (name, state, ledgerId, destinationId) => {
  const before = JSON.stringify(state);
  const expected = removeLedger(state, ledgerId, destinationId);
  if (before !== JSON.stringify(state)) throw new Error('Expo remove mutated source');
  cases.push({ name, mode: 'remove', state, ledgerId, destinationId, expected, unchanged: expected === state });
};
const rename = (name, state, ledgerId, changes) => {
  const expectedChanges = Object.fromEntries(Object.entries(changes).map(([key, value]) =>
    [key, value === null ? undefined : value]));
  const expected = { ...state, ledgers: getLedgers(state).map((ledger) =>
    ledger.id === ledgerId ? { ...ledger, ...expectedChanges } : ledger) };
  cases.push({ name, mode: 'rename', state, ledgerId, changes, expected });
};
remove('implicit default and business fallback', implicit, 'business', 'personal');
remove('multiple household groups and pinned old owners', custom, 'home', 'ind');
remove('remove first personal-kind fallback', custom, 'ind', 'other-home');
remove('nonexistent source', custom, 'absent', 'ind');
remove('nonexistent target', custom, 'home', 'absent');
remove('source and target identical', custom, 'home', 'home');
remove('last group cannot be removed', singleton, 'only', 'only');
rename('implicit group rename materializes defaults', implicit, 'household', { name: '生活費' });
rename('rename keeps tax and unknown fields', custom, 'work', { name: '事業用', icon: 'star', color: '#0f766e' });
rename('explicit clear of appearance', custom, 'other-home', { name: '生活用', color: null });
await writeFile(process.argv[3], JSON.stringify(cases.map((fixture) => ({
  ...fixture, expectedOrder: getOrderedLedgers(fixture.expected).map(({ id }) => id),
}))));
