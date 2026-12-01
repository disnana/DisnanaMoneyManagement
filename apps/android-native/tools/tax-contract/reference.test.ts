import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { requireFinanceState } from '../store/financeState';
import { buildTransactionsCsv } from './format';
import { filterLedger, getLedgerTaxExemption } from './ledgers';
import { computeTaxSummary } from './tax';

it('generates the Expo reference for the native annual tax fixture', () => {
  const directory = process.env.MANE_TAX_PROBE;
  if (!directory) throw new Error('MANE_TAX_PROBE is required');
  const state = requireFinanceState(JSON.parse(readFileSync(join(directory, 'fixture.json'), 'utf8')));
  const yearRows = (ledger: string | null) =>
    filterLedger(state, ledger).transactions.filter((tx) => tx.date.startsWith('2026'));
  const summary = computeTaxSummary(yearRows(null));
  const business = computeTaxSummary(yearRows('business'));
  expect(summary).toMatchObject({
    totalIncome: 33_700, totalWithholding: 3_270, businessAndMiscIncome: 12_700, totalDeductibleExpense: 486,
  });
  expect(business).toMatchObject({ totalIncome: 12_700, totalWithholding: 1_270, totalDeductibleExpense: 186 });
  const selectedLedger = state.ledgers?.find(({ id }) => id === 'business');
  if (!selectedLedger) throw new Error('The fixture requires a business ledger');
  const exemption = getLedgerTaxExemption(selectedLedger, 2026);
  expect(exemption).toEqual({ amount: 0, sourceYear: 2025 });

  writeFileSync(join(directory, 'expected.json'), JSON.stringify({ summary, business, exemption }));
  const accountMap = Object.fromEntries(state.accounts.map(({ id, name }) => [id, name]));
  const sorted = yearRows(null).sort((left, right) => left.date.localeCompare(right.date));
  writeFileSync(join(directory, 'expected.csv'), buildTransactionsCsv(sorted, accountMap, state.customCategories));
});
