import { beforeEach, expect, it, vi } from 'vitest';

const fs = vi.hoisted(() => ({ files: new Map(), directories: new Set(), copy: undefined }));

vi.mock('expo-file-system', () => {
  function join(parts) { return parts.map((part) => part.uri ?? part).join('/'); }
  class Directory {
    constructor(...parts) { this.uri = join(parts); }
    get name() { return this.uri.split('/').at(-1); }
    get exists() { return fs.directories.has(this.uri); }
    create() {
      const parent = this.uri.slice(0, this.uri.lastIndexOf('/'));
      if (parent.startsWith('file:///') && !fs.directories.has(parent)) new Directory(parent).create();
      fs.directories.add(this.uri);
    }
    delete() {
      for (const uri of fs.files.keys()) if (uri.startsWith(`${this.uri}/`)) fs.files.delete(uri);
      for (const uri of fs.directories) if (uri === this.uri || uri.startsWith(`${this.uri}/`)) fs.directories.delete(uri);
    }
    list() {
      return [...fs.directories].filter((uri) => uri.startsWith(`${this.uri}/`) && !uri.slice(this.uri.length + 1).includes('/'))
        .map((uri) => new Directory(uri));
    }
  }
  class File {
    constructor(...parts) { this.uri = join(parts); }
    get exists() { return fs.files.has(this.uri); }
    get size() { return fs.files.get(this.uri)?.length ?? 0; }
    async copy(file) {
      fs.files.set(file.uri, fs.files.get(this.uri).slice());
      await fs.copy?.();
    }
    create() { fs.files.set(this.uri, new Uint8Array()); }
  }
  return { Directory, File, Paths: { document: 'file:///documents' } };
});

import { listReceiptImageCopies, pruneReceiptImageCopies, receiptImageImportKey, removeReceiptImageCopies, saveReceiptImageCopies } from './receiptImageCopies';

const mime = 'image/jpeg';
const original = [new Uint8Array([1, 2, 3]), new Uint8Array([4, 5, 6])];
const pages = original.map((bytes, index) => ({ id: `page-${index}`, uri: `file:///cache/${index}.jpg`, type: mime, bytes: bytes.length }));
const groups = [{ id: 'group-2', pages: [pages[1]] }, { id: 'group-1', pages: [pages[0]] }];
const input = { request: { groups: groups.map(({ id }, index) => ({ id, images: [{ id: `g${index + 1}-p1`, mime_type: mime }] })) } };

beforeEach(() => {
  fs.files.clear();
  fs.directories.clear();
  fs.copy = undefined;
  for (const [index, page] of pages.entries()) fs.files.set(page.uri, original[index]);
});

it('derives a stable import key scoped to the account, job, group, and document', () => {
  const key = receiptImageImportKey('account', 'job', 'receipt', 0);
  expect(key).toMatch(/^[a-f0-9]{64}$/);
  expect(receiptImageImportKey('account', 'job', 'receipt', 0)).toBe(key);
  expect(new Set([key, receiptImageImportKey('other', 'job', 'receipt', 0),
    receiptImageImportKey('account', 'other', 'receipt', 0), receiptImageImportKey('account', 'job', 'other', 0),
    receiptImageImportKey('account', 'job', 'receipt', 1)]).size).toBe(5);
});

it('preserves only the sent, reordered pages and returns the requested document images once after restart', async () => {
  await saveReceiptImageCopies('account', 'job', input, groups, () => true);
  fs.files.delete(pages[0].uri);
  fs.files.delete(pages[1].uri);
  const copies = listReceiptImageCopies('account', 'job', ['g2-p1', 'g2-p1', '../g1-p1', 'g8-p2']);
  expect(copies.map(({ id }) => id)).toEqual(['g2-p1']);
  expect(fs.files.get(copies[0].uri)).toEqual(original[0]);
  expect(listReceiptImageCopies('other', 'job', ['g2-p1'])).toEqual([]);
});

it('never publishes partial copies and cleans up when ownership changes or copying fails', async () => {
  let active = true;
  fs.copy = () => {
    expect(listReceiptImageCopies('account', 'job', ['g1-p1'])).toEqual([]);
    active = false;
  };
  await expect(saveReceiptImageCopies('account', 'job', input, groups, () => active)).rejects.toThrow('画像の控え');
  expect([...fs.files.keys()]).toEqual(pages.map(({ uri }) => uri));
  fs.copy = () => { throw new Error('disk full'); };
  await expect(saveReceiptImageCopies('account', 'job', input, groups, () => true)).rejects.toThrow('空き容量');
  expect([...fs.files.keys()]).toEqual(pages.map(({ uri }) => uri));
});

it('cleans stale jobs while preserving pending and archived copies, and can explicitly remove an archive', async () => {
  for (const id of ['pending', 'archived', 'abandoned']) await saveReceiptImageCopies('account', id, input, groups, () => true);
  await saveReceiptImageCopies('other', 'abandoned', input, groups, () => true);
  pruneReceiptImageCopies('account', new Set(['pending', 'archived']));
  expect(listReceiptImageCopies('account', 'pending', ['g1-p1'])).toHaveLength(1);
  expect(listReceiptImageCopies('account', 'archived', ['g1-p1'])).toHaveLength(1);
  expect(listReceiptImageCopies('account', 'abandoned', ['g1-p1'])).toEqual([]);
  expect(listReceiptImageCopies('other', 'abandoned', ['g1-p1'])).toHaveLength(1);
  removeReceiptImageCopies('account', 'archived');
  expect(listReceiptImageCopies('account', 'archived', ['g1-p1'])).toEqual([]);
});
