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

export type TransactionTemplate = { id: string; name: string; fields: TransactionTemplateFields; folderId?: string };
type TemplateFolder = { id: string; name: string };
type TemplateLibrary = { version: 2; folders: TemplateFolder[]; templates: TransactionTemplate[] };

const storageKey = 'dmm.transaction-templates.v1';
const textFields = [
  'amount', 'pointUsed', 'categoryId', 'accountId', 'toAccountId', 'title', 'memo',
  'ledgerId', 'businessRatio', 'accountingSubject', 'counterparty', 'withholding',
] as const satisfies readonly (keyof TransactionTemplateFields)[];

function isTemplate(value: unknown): value is TransactionTemplate {
  if (!value || typeof value !== 'object') return false;
  const { id, name, fields, folderId } = value as Partial<TransactionTemplate>;
  return typeof id === 'string' && id.startsWith('template-') && typeof name === 'string' && !!name.trim() &&
    (folderId === undefined || typeof folderId === 'string' && folderId.startsWith('folder-')) &&
    !!fields && (fields.type === 'income' || fields.type === 'expense' || fields.type === 'transfer') &&
    (fields.scope === 'personal' || fields.scope === 'business') &&
    textFields.every((key) => typeof fields[key] === 'string') &&
    (fields.advanceFor === undefined || typeof fields.advanceFor === 'string') &&
    (fields.incomeTaxCategory === undefined || typeof fields.incomeTaxCategory === 'string' &&
      Object.hasOwn(INCOME_TAX_CATEGORY_LABELS, fields.incomeTaxCategory));
}

function isFolder(value: unknown): value is TemplateFolder {
  if (!value || typeof value !== 'object') return false;
  const { id, name } = value as Partial<TemplateFolder>;
  return typeof id === 'string' && id.startsWith('folder-') && typeof name === 'string' && !!name.trim();
}

export function readTransactionTemplateLibrary(): TemplateLibrary {
  const stored = kv.getItem(storageKey);
  if (stored === null) return { version: 2, folders: [], templates: [] };
  const parsed: unknown = JSON.parse(stored);
  const library = Array.isArray(parsed) ? { version: 2, folders: [], templates: parsed } :
    parsed as Partial<TemplateLibrary> | null;
  if (!library || library.version !== 2 ||
    !Array.isArray(library.folders) || !library.folders.every(isFolder) ||
    !Array.isArray(library.templates) || !library.templates.every(isTemplate)) {
    throw new Error('Invalid transaction templates');
  }
  const folderIds = new Set(library.folders.map(({ id }) => id));
  if (folderIds.size !== library.folders.length ||
    new Set(library.templates.map(({ id }) => id)).size !== library.templates.length ||
    library.templates.some(({ folderId }) => folderId !== undefined && !folderIds.has(folderId))) {
    throw new Error('Invalid transaction template references');
  }
  return { version: 2, folders: library.folders, templates: library.templates };
}

function writeLibrary(library: TemplateLibrary): void {
  kv.setItem(storageKey, JSON.stringify(library.folders.length ? library : library.templates));
}

export function readTransactionTemplates(): TransactionTemplate[] {
  return readTransactionTemplateLibrary().templates;
}

export function saveTransactionTemplate(name: string, fields: TransactionTemplateFields, id?: string): void {
  const library = readTransactionTemplateLibrary();
  const existing = library.templates.find((item) => item.id === id);
  if (id && !existing) throw new Error('Template no longer exists');
  const template = {
    ...existing,
    id: id ?? `template-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`,
    name: name.trim(),
    fields,
  };
  if (!isTemplate(template)) throw new Error('Invalid transaction template');
  library.templates = existing ? library.templates.map((item) => item.id === id ? template : item) :
    [template, ...library.templates];
  writeLibrary(library);
}

export function deleteTransactionTemplate(id: string): void {
  const library = readTransactionTemplateLibrary();
  library.templates = library.templates.filter((template) => template.id !== id);
  writeLibrary(library);
}

export const transactionTemplateFolderNameLimit = 40;

export function createTransactionTemplateFolder(name: string): void {
  const library = readTransactionTemplateLibrary();
  const label = name.trim();
  if (!label || label.length > transactionTemplateFolderNameLimit) throw new Error('Invalid folder name');
  if (library.folders.some((folder) => folder.name.normalize('NFKC') === label.normalize('NFKC'))) {
    throw new Error('Folder name already exists');
  }
  library.folders.push({
    id: `folder-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`,
    name: label,
  });
  writeLibrary(library);
}

export function moveTransactionTemplate(id: string, folderId?: string): void {
  const library = readTransactionTemplateLibrary();
  const template = library.templates.find((item) => item.id === id);
  if (!template) throw new Error('Template no longer exists');
  if (folderId === undefined) delete template.folderId;
  else {
    if (!library.folders.some((folder) => folder.id === folderId)) throw new Error('Folder no longer exists');
    template.folderId = folderId;
  }
  writeLibrary(library);
}

export function deleteTransactionTemplateFolder(id: string): void {
  const library = readTransactionTemplateLibrary();
  library.folders = library.folders.filter((folder) => folder.id !== id);
  for (const template of library.templates) {
    if (template.folderId === id) delete template.folderId;
  }
  writeLibrary(library);
}
