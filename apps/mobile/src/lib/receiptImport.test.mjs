import { describe, expect, it } from 'vitest';
import {
  initialReceiptItems, receiptATMAccounts, receiptATMImportDraft, receiptImportDraft,
  stageReceiptImport, getReceiptImport, clearReceiptImport,
} from './receiptImport';

const receipt = {
  status: 'success', document_type: 'itemized_receipt', merchant: 'みどり文具店', currency: 'JPY', date: '2026-11-24',
  total_minor: 850,
  items: [{ name: 'ノート', amount_minor: 540 }, { name: 'ペン', amount_minor: 360 }],
};

describe('receipt expense import', () => {
  it('keeps the printed total, including any receipt-wide adjustment, for an unchanged merchant entry', () => {
    const draft = receiptImportDraft(receipt, 'merchant', initialReceiptItems(receipt));
    expect(draft).toMatchObject({ total: 850, entries: [], memo: 'ノート / ペン' });
    expect(receiptImportDraft({ ...receipt, items: [] }, 'merchant', [])).toMatchObject({ total: 850 });
  });

  it('recalculates a grouped total when items are excluded or their amounts are corrected', () => {
    const items = initialReceiptItems(receipt);
    items[0] = { ...items[0], name: '方眼ノート', amount: '510' };
    items[1].included = false;
    expect(receiptImportDraft(receipt, 'merchant', items)).toMatchObject({ total: 510, memo: '方眼ノート' });
    items[0].included = false;
    expect(receiptImportDraft(receipt, 'merchant', items)).toBeUndefined();
  });

  it('builds one positive expense for each corrected, included item', () => {
    const items = initialReceiptItems(receipt);
    items[0] = { ...items[0], name: '手帳', amount: '600' };
    expect(receiptImportDraft(receipt, 'items', items)).toMatchObject({
      total: 960,
      entries: [{ title: '手帳', amount: 600 }, { title: 'ペン', amount: 360 }],
    });
    items[1].amount = '';
    expect(receiptImportDraft(receipt, 'items', items)).toBeUndefined();
    items[1].included = false;
    expect(receiptImportDraft(receipt, 'items', items)).toMatchObject({ total: 600 });
  });

  it('allows a printed yen total when details are missing but refuses foreign or unreadable imports', () => {
    const partial = { ...receipt, status: 'partial', items: [{ name: 'ペン', amount_minor: null }] };
    const edits = initialReceiptItems(partial);
    expect(receiptImportDraft(partial, 'merchant', edits)).toMatchObject({ total: 850 });
    expect(receiptImportDraft(partial, 'items', edits)).toBeUndefined();
    expect(receiptImportDraft({ ...partial, currency: 'USD' }, 'merchant', edits)).toBeUndefined();
    expect(receiptImportDraft({ ...partial, status: 'unreadable' }, 'merchant', edits)).toBeUndefined();
  });

  it('keeps an import accessible only through its own pending ID', () => {
    const draft = receiptImportDraft(receipt, 'items', initialReceiptItems(receipt));
    stageReceiptImport('first', draft);
    expect(getReceiptImport('second')).toBeUndefined();
    clearReceiptImport('second');
    expect(getReceiptImport('first')).toBe(draft);
    clearReceiptImport('first');
    expect(getReceiptImport('first')).toBeUndefined();
  });
});

describe('ATM transfer import', () => {
  const atm = { ...receipt, document_type: 'atm_statement', total_minor: 100_000 };

  it('preserves the detected date and uses the extracted transfer amount, never an ATM balance', () => {
    const document = { ...atm, atm_transfer: { direction: 'deposit', amount_minor: 10_000, fee_minor: 110 } };
    expect(receiptATMImportDraft(document)).toEqual({
      mode: 'atm_transfer', direction: 'deposit', merchant: receipt.merchant, date: '2026-11-24', total: 10_000, fee: 110,
    });
    expect(receiptImportDraft(document, 'merchant', initialReceiptItems(document))).toBeUndefined();
  });

  it('offers manual entry for legacy results and refuses explicit foreign currencies', () => {
    for (const atm_transfer of [null, undefined]) {
      expect(receiptATMImportDraft({ ...atm, status: 'out_of_scope', currency: null, atm_transfer })).toMatchObject({
        mode: 'atm_transfer', direction: null, total: null, fee: null,
      });
    }
    expect(receiptATMImportDraft({ ...atm, currency: 'USD' })).toBeUndefined();
    expect(receiptATMImportDraft(receipt)).toBeUndefined();
  });

  it('selects only yen bank and cash accounts on the right side for both directions', () => {
    const bank = { id: 'bank', type: 'bank' };
    const cash = { id: 'cash', type: 'cash', currency: 'JPY' };
    const accounts = [bank, cash, { id: 'debit', type: 'debit' }, { id: 'usd', type: 'bank', currency: 'USD' }];
    expect(receiptATMAccounts(accounts, 'withdrawal', 'source')).toEqual([bank]);
    expect(receiptATMAccounts(accounts, 'withdrawal', 'destination')).toEqual([cash]);
    expect(receiptATMAccounts(accounts, 'deposit', 'source')).toEqual([cash]);
    expect(receiptATMAccounts(accounts, 'deposit', 'destination')).toEqual([bank]);
  });
});
