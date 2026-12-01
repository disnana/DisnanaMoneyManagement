import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const [reference, directory] = process.argv.slice(2);
const { parseMonemyCsv, planMonemyImport } = await import(pathToFileURL(resolve(reference)).href);
const header = '日付,区分,項目,収入金額,支出金額,内容,メモ';
const escape = value => '"' + value.replaceAll('"', '""') + '"';
const expense = ['2026-11-20', '支出', '昼食 / 😸', '', '123.0', '外食, メモ "あり"', '本文\r\nメモ 😺 / \\ \u0001'].map(escape).join(',');
const income = '2026-11-19,収入,給与,5000.0,,,給与メモ';
const zero = '0000-02-29,支出,,,0,,';
const max = '2026-11-21,収入,,9007199254740991,,,';
const csv = '\uFEFF' + [header, ',,,,,,,,,,', expense, expense, income, zero].join('\r\n') + '\r\n';
const digest = value => createHash('sha256').update(value, 'utf16le').digest('hex');
const rows = parseMonemyCsv(csv, digest);
const accountId = "口座 / 😸?!'()";
const account = { id: accountId, name: '現金', initialBalance: 1200, type: 'cash', usageScope: 'business', ledgerId: 'ledger' };
const state = {
  accounts: [account, { ...account, id: 'second', usageScope: 'personal' },
    { ...account, id: 'foreign', currency: 'USD' }, { ...account, id: 'debit', type: 'debit' }],
  transactions: [], budgets: [{ categoryId: 'food', monthlyLimit: 5000 }],
};
const first = rows[0];
const canonical = JSON.stringify([first.date, first.type, first.category, first.amount, first.title, first.memo]);
const legacyId = `tx_monemy_${encodeURIComponent(canonical)}_1_${encodeURIComponent(accountId)}`;
const oldCategory = { id: `custom_monemy_${first.type}_${encodeURIComponent(first.category)}`,
  name: first.category, type: first.type, color: '#112233' };
state.customCategories = [oldCategory];
state.transactions = [{ id: legacyId, accountId, categoryId: oldCategory.id }];
const planned = planMonemyImport(state, rows, accountId);
const { source: unused, ...preview } = planned;
const second = parseMonemyCsv(header + '\n' + max, digest);
writeFileSync(resolve(directory, 'sample.csv'), csv);
writeFileSync(resolve(directory, 'maximum.csv'), header + '\n' + max);
writeFileSync(resolve(directory, 'expected.json'), JSON.stringify({ header, rows, state, accountId, preview, max: second }));
