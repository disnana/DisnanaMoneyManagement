import { beforeEach, describe, expect, it, vi } from 'vitest';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';

const fs = vi.hoisted(() => ({ files: new Map(), directories: new Set(), write: undefined, failListing: undefined, listings: 0, reads: 0 }));

vi.mock('@noble/hashes/sha2.js', async (importOriginal) => {
  const real = await importOriginal();
  return { ...real, sha256: vi.fn(real.sha256) };
});

vi.mock('react-native', () => ({ Platform: { OS: 'android' } }));
vi.mock('expo-file-system', () => {
  const join = (...parts) => parts.map((part) => part.uri ?? part).join('/');
  const directChild = (parent, uri) => uri.startsWith(`${parent}/`) && !uri.slice(parent.length + 1).includes('/');

  class Directory {
    constructor(...parts) { this.uri = join(...parts); }
    get name() { return this.uri.split('/').at(-1); }
    get exists() { return fs.directories.has(this.uri); }
    create() {
      const parent = this.uri.slice(0, this.uri.lastIndexOf('/'));
      if (!fs.directories.has(parent)) new Directory(parent).create();
      fs.directories.add(this.uri);
    }
    list() {
      fs.listings += 1;
      if (this.uri === fs.failListing) throw new Error('directory unavailable');
      return [
        ...Array.from(fs.directories).filter((uri) => directChild(this.uri, uri)).map((uri) => new Directory(uri)),
        ...Array.from(fs.files.keys()).filter((uri) => directChild(this.uri, uri)).map((uri) => new File(uri)),
      ];
    }
    delete() {
      for (const uri of fs.files.keys()) if (uri.startsWith(`${this.uri}/`)) fs.files.delete(uri);
      for (const uri of fs.directories) if (uri === this.uri || uri.startsWith(`${this.uri}/`)) fs.directories.delete(uri);
    }
  }

  class File {
    constructor(...parts) { this.uri = join(...parts); }
    get name() { return this.uri.split('/').at(-1); }
    get exists() { return fs.files.has(this.uri); }
    get size() { return fs.files.get(this.uri)?.length ?? 0; }
    async bytes() {
      fs.reads += 1;
      return fs.files.get(this.uri).slice();
    }
    async write(bytes) {
      fs.files.set(this.uri, bytes.slice());
      await fs.write?.(this);
    }
    create() { fs.files.set(this.uri, new Uint8Array()); }
    delete() { fs.files.delete(this.uri); }
  }

  return { Directory, File, Paths: { document: 'file:///documents' } };
});

import {
  attachTransactionImage, hasTransactionAttachmentContent, listTransactionAttachments, listTransactionsWithAttachments,
  reconcileTransactionAttachments,
  removeTransactionAttachment, transactionAttachmentLimit, transactionAttachmentMaxBytes,
} from './transactionAttachments';

const source = 'file:///cache/photo.jpg';
const image = Uint8Array.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
const visible = () => true;
const attachmentRoot = 'file:///documents/transaction-images';
const legacyDirectory = (id) => `${attachmentRoot}/${bytesToHex(sha256(utf8ToBytes(id)))}`;

beforeEach(() => {
  fs.files.clear();
  fs.files.set(source, image);
  fs.directories.clear();
  fs.directories.add('file:///documents');
  fs.write = undefined;
  fs.failListing = undefined;
  fs.listings = 0;
  fs.reads = 0;
  reconcileTransactionAttachments(['../../different/取引', 'retained', 'deleted', 'other', 'id'].map((id) => ({ id })), { startup: true });
});

describe('transaction image attachments', () => {
  it('deduplicates identical images across transactions and removes content only after the last link', async () => {
    const importedId = '../../different/取引';
    const write = vi.fn();
    fs.write = write;
    const original = await attachTransactionImage(importedId, source, visible);
    const second = await attachTransactionImage('other', source, visible);
    await expect(attachTransactionImage(importedId, source, visible)).resolves.toBeUndefined();
    expect(write).toHaveBeenCalledTimes(1);
    expect(await hasTransactionAttachmentContent(importedId, source)).toBe(true);

    const [attachment] = listTransactionAttachments(importedId);
    expect(attachment).toEqual(original);
    expect(attachment.uri).toMatch(/^file:\/\/\/documents\/transaction-images\/content\/[0-9a-f]{64}\.jpg$/);
    expect(second.uri).toBe(attachment.uri);
    expect(fs.files.get(attachment.uri)).toEqual(image);
    removeTransactionAttachment(importedId, '../../photo.jpg');
    expect(listTransactionAttachments(importedId)).toHaveLength(1);
    expect(listTransactionsWithAttachments([{ id: importedId }, { id: 'other' }, { id: 'id' }])).toEqual(new Set([importedId, 'other']));

    removeTransactionAttachment(importedId, attachment.name);
    expect(listTransactionAttachments(importedId)).toEqual([]);
    expect(listTransactionAttachments('other')).toHaveLength(1);
    expect(fs.files.has(attachment.uri)).toBe(true);
    removeTransactionAttachment('other', second.name);
    expect(listTransactionsWithAttachments([{ id: importedId }, { id: 'other' }])).toEqual(new Set());
    expect([...fs.files.keys()]).toEqual([source]);
  });

  it('does not publish a partial copy or keep it after an edit loses its active transaction', async () => {
    fs.write = () => {
      expect(listTransactionAttachments('id')).toEqual([]);
      throw new Error('disk full');
    };
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('disk full');
    expect([...fs.files.keys()]).toEqual([source]);

    let active = true;
    fs.write = () => { active = false; };
    await attachTransactionImage('id', source, () => active);
    expect(listTransactionAttachments('id')).toEqual([]);
    expect([...fs.files.keys()]).toEqual([source]);

    // The route can still be mounted when an asynchronous copy completes after a deletion.
    fs.write = () => {
      reconcileTransactionAttachments([], { updatedId: 'id' });
      reconcileTransactionAttachments([{ id: 'id' }]);
    };
    await attachTransactionImage('id', source, visible);
    expect(listTransactionAttachments('id')).toEqual([]);
    expect([...fs.files.keys()]).toEqual([source]);
  });

  it('rejects fake and oversized images and enforces the per-transaction count', async () => {
    fs.files.set(source, new Uint8Array(8));
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('JPEG');
    fs.files.set(source, new Uint8Array(transactionAttachmentMaxBytes + 1));
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('8 MB');

    fs.files.set(source, image);
    for (let index = 0; index < transactionAttachmentLimit; index++) {
      fs.files.set(source, Uint8Array.from([...image, index]));
      await attachTransactionImage('id', source, visible);
    }
    await expect(attachTransactionImage('id', source, visible)).resolves.toBeUndefined();
    fs.files.set(source, image);
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('枚まで');
    expect(listTransactionAttachments('id')).toHaveLength(transactionAttachmentLimit);
  });

  it('preserves images for surviving transactions and removes orphan and abandoned files', async () => {
    await attachTransactionImage('deleted', source, visible);
    await attachTransactionImage('retained', source, visible);
    const [retained] = listTransactionAttachments('retained');
    const directory = legacyDirectory('retained');
    fs.files.set(`${directory}/a-1234567890.jpg`, image.slice(0, 2));
    fs.files.set(`${directory}/b-1234567890.jpg.ready`, new Uint8Array());
    const orphan = `${attachmentRoot}/content/${'0'.repeat(64)}.jpg`;
    fs.files.set(orphan, image.slice(0, 2));

    reconcileTransactionAttachments([{ id: 'retained' }], { startup: true });
    expect([...fs.files.keys()]).toEqual([source, retained.uri, `${retained.uri}.ready`,
      `${directory}/${retained.name}.${bytesToHex(sha256(image))}.ref`]);
    reconcileTransactionAttachments([], { updatedId: 'retained' });
    expect([...fs.files.keys()]).toEqual([source]);
  });

  it('preserves legacy files and recognizes existing content before adding a new link', async () => {
    const directory = legacyDirectory('retained');
    fs.directories.add(attachmentRoot);
    fs.directories.add(directory);
    const name = 'a-1234567890.jpg';
    const uri = `${directory}/${name}`;
    fs.files.set(uri, image);
    fs.files.set(`${uri}.ready`, new Uint8Array());
    await expect(attachTransactionImage('retained', source, visible)).resolves.toBeUndefined();
    expect(listTransactionAttachments('retained')).toEqual([{ name, uri }]);
    expect(await hasTransactionAttachmentContent('retained', source)).toBe(true);
    expect(listTransactionsWithAttachments([{ id: 'other' }, { id: 'retained' }])).toEqual(new Set(['retained']));
    expect(listTransactionsWithAttachments([{ id: 'other' }])).toEqual(new Set());
    expect([...fs.files.keys()]).toEqual([source, uri, `${uri}.ready`]);
  });

  it('shares an in-flight write and preserves it through cleanup until another transaction links it', async () => {
    let release;
    const write = vi.fn(() => new Promise((resolve) => { release = resolve; }));
    fs.write = write;
    const first = attachTransactionImage('retained', source, visible);
    const second = attachTransactionImage('other', source, visible);
    await vi.waitFor(() => expect(write).toHaveBeenCalledTimes(1));
    expect(listTransactionsWithAttachments([{ id: 'retained' }, { id: 'other' }])).toEqual(new Set());
    reconcileTransactionAttachments([{ id: 'other' }], { startup: true });
    release();
    await expect(first).resolves.toBeUndefined();
    const attachment = await second;
    expect(write).toHaveBeenCalledTimes(1);
    expect(fs.files.get(attachment.uri)).toEqual(image);
    expect(listTransactionAttachments('other')).toEqual([attachment]);
  });

  it('does not delete content when any potentially referring folder is unreadable', async () => {
    const first = await attachTransactionImage('retained', source, visible);
    const second = await attachTransactionImage('other', source, visible);
    fs.failListing = legacyDirectory('other');
    removeTransactionAttachment('retained', first.name);
    expect(fs.files.has(first.uri)).toBe(true);
    expect(() => listTransactionsWithAttachments([{ id: 'other' }])).toThrow('directory unavailable');
    fs.failListing = undefined;
    removeTransactionAttachment('other', second.name);
    expect([...fs.files.keys()]).toEqual([source]);
  });

  it('indexes large attachment sets and reuses the index without reading images or relisting folders', () => {
    const transactions = Array.from({ length: 10_000 }, (_, id) => ({ id: `sample-${id}` }));
    const attached = transactions.slice(-1_000);
    fs.directories.add(attachmentRoot);
    for (const { id } of attached) {
      const directory = legacyDirectory(id);
      fs.directories.add(directory);
      const uri = `${directory}/a-1234567890.jpg`;
      fs.files.set(uri, image);
      fs.files.set(`${uri}.ready`, new Uint8Array());
    }

    sha256.mockClear();
    const first = listTransactionsWithAttachments(transactions);
    expect(first).toEqual(new Set(attached.map(({ id }) => id)));
    const initialListings = fs.listings;
    expect(initialListings).toBe(1_001);
    expect(sha256).toHaveBeenCalledTimes(10_000);
    sha256.mockClear();
    for (let iteration = 0; iteration < 3; iteration++) {
      expect(listTransactionsWithAttachments(transactions)).toEqual(first);
    }
    const freshCandidateList = transactions.filter(({ id }) => id.endsWith('0'));
    expect(listTransactionsWithAttachments(freshCandidateList).size).toBe(100);
    expect(fs.listings - initialListings).toBe(0);
    expect(sha256).not.toHaveBeenCalled();
    expect(fs.reads).toBe(0);
  });

  it('keeps a warm index current after shared links change and resets it when the ledger reloads', async () => {
    const candidates = [{ id: 'retained' }, { id: 'other' }, { id: 'id' }];
    expect(listTransactionsWithAttachments(candidates)).toEqual(new Set());

    const first = await attachTransactionImage('retained', source, visible);
    const second = await attachTransactionImage('other', source, visible);
    let listings = fs.listings;
    expect(listTransactionsWithAttachments(candidates)).toEqual(new Set(['retained', 'other']));
    expect(fs.listings).toBe(listings);

    removeTransactionAttachment('retained', first.name);
    expect(fs.files.has(second.uri)).toBe(true);
    listings = fs.listings;
    expect(listTransactionsWithAttachments(candidates)).toEqual(new Set(['other']));
    expect(fs.listings).toBe(listings);

    const restored = legacyDirectory('id');
    fs.directories.add(restored);
    fs.files.set(`${restored}/a-1234567890.jpg`, image);
    fs.files.set(`${restored}/a-1234567890.jpg.ready`, new Uint8Array());
    reconcileTransactionAttachments(candidates.filter(({ id }) => id !== 'other'), { startup: true });
    sha256.mockClear();
    expect(listTransactionsWithAttachments(candidates)).toEqual(new Set(['id']));
    expect(sha256).not.toHaveBeenCalled();
    expect(fs.files.has(second.uri)).toBe(false);
  });
});
