import { INCOME_TAX_CATEGORY_LABELS } from '@dmm/core/data/categories';
import type { IncomeTaxCategory, TransactionScope, TransactionType } from '@dmm/core/types/finance';
import { kv } from './kv';

export type TransactionTemplateFields = {
  type: TransactionType;
  amount: string;
  pointUsed: string;
  categoryId: string;
  accountId: string;
  toAccountId: string;
  title: string;
  memo: string;
  scope: TransactionScope;
  ledgerId: string;
  businessRatio: string;
  accountingSubject: string;
  counterparty: string;
  incomeTaxCategory?: IncomeTaxCategory;
  withholding: string;
  advanceFor?: string;
};

type TransactionTemplate = { id: string; name: string; fields: TransactionTemplateFields };

const storageKey = 'dmm.transaction-templates.v1';
const textFields = [
  'amount', 'pointUsed', 'categoryId', 'accountId', 'toAccountId', 'title', 'memo',
  'ledgerId', 'businessRatio', 'accountingSubject', 'counterparty', 'withholding',
] as const satisfies readonly (keyof TransactionTemplateFields)[];

function isTemplate(value: unknown): value is TransactionTemplate {
  if (!value || typeof value !== 'object') return false;
  const { id, name, fields } = value as Partial<TransactionTemplate>;
  return typeof id === 'string' && id.startsWith('template-') && typeof name === 'string' && !!name.trim() &&
    !!fields && (fields.type === 'income' || fields.type === 'expense' || fields.type === 'transfer') &&
    (fields.scope === 'personal' || fields.scope === 'business') &&
    textFields.every((key) => typeof fields[key] === 'string') &&
    (fields.advanceFor === undefined || typeof fields.advanceFor === 'string') &&
    (fields.incomeTaxCategory === undefined || typeof fields.incomeTaxCategory === 'string' &&
      Object.hasOwn(INCOME_TAX_CATEGORY_LABELS, fields.incomeTaxCategory));
}

export function readTransactionTemplates(): TransactionTemplate[] {
  const stored = kv.getItem(storageKey);
  if (stored === null) return [];
  const templates: unknown = JSON.parse(stored);
  if (!Array.isArray(templates) || !templates.every(isTemplate) ||
    new Set(templates.map((template) => template.id)).size !== templates.length) {
    throw new Error('Invalid transaction templates');
  }
  return templates;
}

export function saveTransactionTemplate(name: string, fields: TransactionTemplateFields, id?: string): void {
  const templates = readTransactionTemplates();
  if (id && !templates.some((template) => template.id === id)) throw new Error('Template no longer exists');
  const template = {
    id: id ?? `template-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`,
    name: name.trim(),
    fields,
  };
  if (!isTemplate(template)) throw new Error('Invalid transaction template');
  const next = id ? templates.map((item) => item.id === id ? template : item) : [template, ...templates];
  kv.setItem(storageKey, JSON.stringify(next));
}

export function deleteTransactionTemplate(id: string): void {
  const templates = readTransactionTemplates();
  kv.setItem(storageKey, JSON.stringify(templates.filter((template) => template.id !== id)));
}
