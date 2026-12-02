import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createTransactionTemplateFolder, deleteTransactionTemplate, deleteTransactionTemplateFolder,
  moveTransactionTemplate, readTransactionTemplateLibrary, readTransactionTemplates, saveTransactionTemplate,
} from './transactionTemplates';

const storage = vi.hoisted(() => ({ value: null }));
vi.mock('./kv', () => ({ kv: {
  getItem: () => storage.value,
  setItem: (_key, value) => { storage.value = value; },
} }));

const expense = {
  type: 'expense', amount: '3200', pointUsed: '200', categoryId: 'food',
  accountId: 'cash-1', toAccountId: '', title: '食材', memo: '', scope: 'personal',
  ledgerId: 'personal', businessRatio: '100', accountingSubject: '', counterparty: '', withholding: '',
};

describe('transaction templates', () => {
  beforeEach(() => { storage.value = null; });

  it('stores and recalls manual expense, income and transfer drafts, including blank amounts', () => {
    const income = { ...expense, type: 'income', amount: '', pointUsed: '', incomeTaxCategory: 'salary' };
    const transfer = { ...expense, type: 'transfer', accountId: 'bank-1', toAccountId: 'cash-1', categoryId: '', pointUsed: '' };
    saveTransactionTemplate('  食材  ', expense);
    saveTransactionTemplate('給与', income);
    saveTransactionTemplate('出金', transfer);
    const templates = readTransactionTemplates();
    expect(templates.map(({ name, fields }) => ({ name, fields }))).toEqual([
      { name: '出金', fields: transfer }, { name: '給与', fields: income }, { name: '食材', fields: expense },
    ]);
    expect(new Set(templates.map(({ id }) => id)).size).toBe(3);
  });

  it('updates and removes by id without changing another template with the same name', () => {
    saveTransactionTemplate('食材', expense);
    saveTransactionTemplate('食材', { ...expense, title: '週末の買い物' });
    const [current, other] = readTransactionTemplates();
    saveTransactionTemplate('週末用', { ...current.fields, amount: '5000' }, current.id);
    const [updated, unchanged] = readTransactionTemplates();
    expect(updated).toMatchObject({ id: current.id, name: '週末用', fields: { amount: '5000' } });
    expect(unchanged).toEqual(other);
    deleteTransactionTemplate(current.id);
    expect(readTransactionTemplates()).toEqual([other]);
    expect(() => saveTransactionTemplate('週末用', expense, current.id)).toThrow();
  });

  it('recalls a saved template after the template module reloads', async () => {
    saveTransactionTemplate('食材', expense);
    const [saved] = readTransactionTemplates();
    vi.resetModules();
    const restarted = await import('./transactionTemplates');
    expect(restarted.readTransactionTemplates()).toEqual([saved]);
  });

  it('keeps older templates and allows opt-in folders and moves', () => {
    saveTransactionTemplate('食材', expense);
    expect(Array.isArray(JSON.parse(storage.value))).toBe(true);
    const [previous] = readTransactionTemplates();
    createTransactionTemplateFolder('週末');
    const [folder] = readTransactionTemplateLibrary().folders;
    expect(readTransactionTemplates()).toEqual([previous]);
    moveTransactionTemplate(previous.id, folder.id);
    saveTransactionTemplate('買い物', expense, previous.id);
    expect(readTransactionTemplates()[0]).toMatchObject({ id: previous.id, name: '買い物', folderId: folder.id });
    moveTransactionTemplate(previous.id);
    expect(readTransactionTemplates()[0]).not.toHaveProperty('folderId');
  });

  it('returns templates to the main list when their folder is deleted', () => {
    createTransactionTemplateFolder('週末');
    const [folder] = readTransactionTemplateLibrary().folders;
    saveTransactionTemplate('食材', expense);
    const [previous] = readTransactionTemplates();
    moveTransactionTemplate(previous.id, folder.id);
    deleteTransactionTemplateFolder(folder.id);
    expect(readTransactionTemplateLibrary().folders).toEqual([]);
    expect(readTransactionTemplates()).toEqual([previous]);
    expect(Array.isArray(JSON.parse(storage.value))).toBe(true);
    const stored = storage.value;
    expect(() => moveTransactionTemplate(previous.id, folder.id)).toThrow();
    expect(storage.value).toBe(stored);
  });

  it('preserves an unreadable store if a mutation is attempted', () => {
    storage.value = '{invalid';
    expect(() => saveTransactionTemplate('食材', expense)).toThrow();
    expect(() => deleteTransactionTemplate('template-missing')).toThrow();
    expect(storage.value).toBe('{invalid');
  });
});
