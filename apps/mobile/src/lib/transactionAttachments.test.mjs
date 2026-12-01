import { createHash } from 'node:crypto';
import { Directory, File } from 'expo-file-system';
import { encodeAttachmentManifest } from './attachmentBackupFormat';
import * as attachmentStorage from './transactionAttachments';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';

const fs = vi.hoisted(() => ({
  files: new Map(), directories: new Set(), write: undefined, create: undefined, failListing: undefined, listings: 0, reads: 0,
  emptyListings: new Set(), strictList: vi.fn(),
}));

vi.mock('@noble/hashes/sha2.js', async (importOriginal) => {
  const real = await importOriginal();
  return { ...real, sha256: Object.assign(vi.fn((bytes) => real.sha256(bytes)), real.sha256) };
});

vi.mock('react-native', () => ({ Platform: { OS: 'android' } }));
vi.mock('expo-file-system/legacy', () => ({ readDirectoryAsync: fs.strictList }));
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
      if (fs.emptyListings.has(this.uri)) return [];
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
    open() {
      let offset = 0;
      return {
        readBytes: (size) => {
          const part = fs.files.get(this.uri).slice(offset, offset + size);
          offset += part.length;
          return part;
        },
        writeBytes: (part) => {
          const previous = fs.files.get(this.uri);
          const bytes = new Uint8Array(offset + part.length);
          bytes.set(previous);
          bytes.set(part, offset);
          fs.files.set(this.uri, bytes);
          offset += part.length;
        },
        close: () => {},
      };
    }
    create() {
      fs.create?.(this);
      fs.files.set(this.uri, new Uint8Array());
    }
    delete() { fs.files.delete(this.uri); }
  }

  return { Directory, File, FileMode: { ReadOnly: 'r', WriteOnly: 'w' }, Paths: { document: 'file:///documents', cache: 'file:///cache' } };
});

import {
  attachTransactionImage, hasTransactionAttachmentContent, listTransactionAttachments, listTransactionsWithAttachments,
  reconcileTransactionAttachments,
  removeTransactionAttachment, subscribeTransactionAttachmentSearch, transactionAttachmentLimit, transactionAttachmentMaxBytes,
} from './transactionAttachments';
import {
  discardAttachmentBackup, exportAttachmentBackupPart, prepareAttachmentBackup, restoreAttachmentBackup, stageAttachmentBackup,
} from './transactionAttachmentBackup';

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
  fs.directories.add('file:///cache');
  fs.write = undefined;
  fs.create = undefined;
  fs.failListing = undefined;
  fs.emptyListings.clear();
  fs.strictList.mockReset().mockImplementation(async (uri) => {
    const parent = `${uri.replace(/\/$/, '')}/`;
    return [...fs.directories, ...fs.files.keys()].filter((name) => name.startsWith(parent) &&
      !name.slice(parent.length).includes('/')).map((name) => name.slice(parent.length));
  });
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

  it('preserves shared content when the root returns an empty listing while content exists', async () => {
    const first = await attachTransactionImage('retained', source, visible);
    const second = await attachTransactionImage('other', source, visible);
    fs.emptyListings.add(attachmentRoot);
    removeTransactionAttachment('retained', first.name);
    reconcileTransactionAttachments([{ id: 'other' }], { startup: true });
    expect(fs.files.get(second.uri)).toEqual(image);
    expect(fs.strictList).not.toHaveBeenCalled();

    fs.emptyListings.clear();
    expect(listTransactionAttachments('other')).toEqual([second]);
    removeTransactionAttachment('other', second.name);
    expect(fs.files.has(second.uri)).toBe(false);
  });

  it('keeps a live attachment directory when the modern listing silently loses its children', async () => {
    const first = await attachTransactionImage('retained', source, visible);
    const second = await attachTransactionImage('other', source, visible);
    fs.emptyListings.add(legacyDirectory('other'));
    reconcileTransactionAttachments([{ id: 'retained' }, { id: 'other' }], { startup: true });
    expect(fs.directories.has(legacyDirectory('other'))).toBe(true);

    fs.strictList.mockRejectedValueOnce(new Error('Android could not list directory'));
    removeTransactionAttachment('retained', first.name);
    await Promise.resolve();
    expect(fs.strictList).toHaveBeenCalledWith(legacyDirectory('other'));
    reconcileTransactionAttachments([{ id: 'other' }], { startup: true });
    await Promise.resolve();
    expect(fs.strictList).toHaveBeenCalledTimes(2);
    expect(fs.files.get(second.uri)).toEqual(image);
    // The explicit removal cannot trust a false empty listing either.
    removeTransactionAttachment('other', second.name);
    expect(fs.directories.has(legacyDirectory('other'))).toBe(true);

    fs.emptyListings.clear();
    expect(listTransactionAttachments('other')).toEqual([second]);
    removeTransactionAttachment('other', second.name);
    expect(fs.files.has(second.uri)).toBe(false);
  });

  it('reclaims an unreferenced image after the native API confirms unrelated folders are empty', async () => {
    const attachment = await attachTransactionImage('retained', source, visible);
    const empty = legacyDirectory('other');
    fs.directories.add(empty);
    removeTransactionAttachment('retained', attachment.name);
    expect(fs.files.has(attachment.uri)).toBe(true);
    await Promise.resolve();
    expect(fs.strictList).toHaveBeenCalledWith(empty);
    expect(fs.files.has(attachment.uri)).toBe(false);
  });

  it('does not use an old empty-directory result after a new link was committed', async () => {
    const attachment = await attachTransactionImage('retained', source, visible);
    const empty = legacyDirectory('other');
    fs.directories.add(empty);
    let confirmEmpty;
    fs.strictList.mockImplementationOnce(() => new Promise((resolve) => { confirmEmpty = resolve; }));
    removeTransactionAttachment('retained', attachment.name);
    expect(fs.strictList).toHaveBeenCalledWith(empty);
    const linked = await attachTransactionImage('other', source, visible);
    confirmEmpty([]);
    await Promise.resolve();
    expect(listTransactionAttachments('other')).toEqual([linked]);
    expect(fs.files.get(linked.uri)).toEqual(image);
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

  it('refreshes an open search once when several image links are saved together', async () => {
    const candidates = [{ id: 'retained' }, { id: 'other' }];
    expect(listTransactionsWithAttachments(candidates).size).toBe(0);
    const refresh = vi.fn(() => listTransactionsWithAttachments(candidates));
    const unsubscribe = subscribeTransactionAttachmentSearch(refresh);
    vi.useFakeTimers();
    try {
      const first = await attachTransactionImage('retained', source, visible);
      await attachTransactionImage('other', source, visible);
      const listings = fs.listings;
      vi.runOnlyPendingTimers();
      expect(refresh).toHaveBeenCalledTimes(1);
      expect(refresh.mock.results[0].value).toEqual(new Set(['retained', 'other']));
      expect(fs.listings).toBe(listings);
      unsubscribe();
      removeTransactionAttachment('retained', first.name);
      vi.runOnlyPendingTimers();
      expect(refresh).toHaveBeenCalledTimes(1);
    } finally {
      unsubscribe();
      vi.useRealTimers();
    }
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

describe('attachment backup', () => {
  async function exportAttachmentBackup(transactions, active, share) {
    const plan = await prepareAttachmentBackup(transactions, active);
    expect(plan.parts).toHaveLength(1);
    return exportAttachmentBackupPart(plan, 0, active, share);
  }
  const first = { id: '../../different/取引' };
  const second = { id: 'other' };
  const transactions = [first, second];

  async function archive() {
    await attachTransactionImage(first.id, source, visible);
    await attachTransactionImage(second.id, source, visible);
    let file;
    await expect(exportAttachmentBackup(transactions, visible, (saved) => { file = saved; })).resolves.toBe(2);
    return file;
  }

  it('writes one v2 image body for two transactions using the same stored URI', async () => {
    const file = await archive();
    for (const { id } of transactions) {
      for (const attachment of listTransactionAttachments(id)) removeTransactionAttachment(id, attachment.name);
    }

    const bytes = Buffer.from(fs.files.get(file.uri));
    expect(bytes.toString('ascii', 0, 8)).toBe('DMMIMG2\n');
    const manifestLength = bytes.readUInt32BE(8);
    expect(bytes.subarray(12 + manifestLength, -32)).toEqual(Buffer.from(image));
    const backup = await stageAttachmentBackup(file, transactions, visible);
    expect(backup.images.map(({ transactionId }) => transactionId)).toEqual([first.id, second.id]);
    expect(backup.images[0].file).toBe(backup.images[1].file);
    await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 2, skipped: 0 });
    discardAttachmentBackup(backup);
  });

  it('splits an export above 128 MiB without staging files', async () => {
    const transactions = Array.from({ length: 17 }, (_, id) => ({ id: `large-image-${id}` }));
    const directories = transactions.map(({ id }) => legacyDirectory(id));
    const paths = directories.map((directory) => `${directory}/a-1234567890.jpg`);
    fs.directories.add(attachmentRoot);
    for (const directory of directories) fs.directories.add(directory);
    for (const uri of paths) {
      fs.files.set(uri, image);
      fs.files.set(`${uri}.ready`, new Uint8Array());
    }
    // Only the native size and header are needed to plan, even for a large ledger.
    const original = Object.getOwnPropertyDescriptor(File.prototype, 'size').get;
    const size = vi.spyOn(File.prototype, 'size', 'get').mockImplementation(function () {
      return paths.includes(this.uri) ? 8 * 1024 * 1024 : original.call(this);
    });
    try {
      const plan = await prepareAttachmentBackup(transactions, visible);
      expect(plan.parts.map(({ bytes, links }) => [bytes, links])).toEqual([[128 * 1024 * 1024, 16], [8 * 1024 * 1024, 1]]);
      expect(fs.reads).toBe(0);
      expect([...fs.files.keys()].some((uri) => uri.endsWith('.dmmimages'))).toBe(false);
    } finally {
      size.mockRestore();
    }
  });

  it('caps each part at 1,024 distinct images', async () => {
    const transactions = Array.from({ length: 1_025 }, (_, id) => ({ id: `unique-${id}` }));
    const ids = new Set(transactions.map(({ id }) => id));
    for (const id of ids) fs.files.set(`file:///cache/${id}.jpg`, image);
    const listIds = vi.spyOn(attachmentStorage, 'listTransactionsWithAttachments').mockReturnValue(ids);
    const listImages = vi.spyOn(attachmentStorage, 'listTransactionAttachments').mockImplementation((id) => {
      return [{ name: 'sample.jpg', uri: `file:///cache/${id}.jpg` }];
    });
    try {
      const plan = await prepareAttachmentBackup(transactions, visible);
      expect(plan.parts.map(({ entries }) => entries.length)).toEqual([1_024, 1]);
      expect(plan.parts.flatMap(({ entries }) => entries.flatMap(({ image }) => image.transactionIds))).toEqual([...ids]);
    } finally {
      listIds.mockRestore();
      listImages.mockRestore();
    }
  });

  it('caps each part to 4,096 links and assigns every reference once', async () => {
    const transactions = Array.from({ length: 4_097 }, (_, id) => ({ id: `link-${id}` }));
    const ids = new Set(transactions.map(({ id }) => id));
    const listIds = vi.spyOn(attachmentStorage, 'listTransactionsWithAttachments').mockReturnValue(ids);
    const listImages = vi.spyOn(attachmentStorage, 'listTransactionAttachments').mockReturnValue([{ name: 'sample.jpg', uri: source }]);
    try {
      const plan = await prepareAttachmentBackup(transactions, visible);
      expect(plan.parts.map(({ entries, links, bytes }) => [entries.length, links, bytes])).toEqual([[1, 4_096, image.length], [1, 1, image.length]]);
      expect(plan.parts.flatMap(({ entries }) => entries[0].image.transactionIds)).toEqual([...ids]);
    } finally {
      listIds.mockRestore();
      listImages.mockRestore();
    }
  });

  it('keeps split manifests bounded and restores every standalone part in reverse order', async () => {
    const transactions = Array.from({ length: 180 }, (_, id) => ({ id: `共有${id}`.padEnd(1024, '画像') }));
    reconcileTransactionAttachments(transactions);
    const ids = new Set(transactions.map(({ id }) => id));
    const listIds = vi.spyOn(attachmentStorage, 'listTransactionsWithAttachments').mockReturnValue(ids);
    const listImages = vi.spyOn(attachmentStorage, 'listTransactionAttachments').mockReturnValue([{ name: 'sample.jpg', uri: source }]);
    let plan;
    try {
      plan = await prepareAttachmentBackup(transactions, visible);
      expect(plan.parts).toHaveLength(2);
      expect([...fs.files.keys()].filter((uri) => uri.endsWith('.dmmimages'))).toEqual([]);
    } finally {
      listIds.mockRestore();
      listImages.mockRestore();
    }
    for (const index of [1, 0]) {
      const pending = [];
      await exportAttachmentBackupPart(plan, index, visible, async (file) => { pending.push(file); });
      expect(pending).toHaveLength(1);
      const [file] = pending;
      expect(file.name).toMatch(new RegExp(`-${index + 1}-of-2\\.dmmimages$`));
      const contents = fs.files.get(file.uri);
      expect(new DataView(contents.buffer).getUint32(8)).toBeLessThanOrEqual(1024 * 1024);
      const staged = await stageAttachmentBackup(file, transactions, visible);
      await expect(restoreAttachmentBackup(staged, visible)).resolves.toEqual({ added: plan.parts[index].links, skipped: 0 });
      discardAttachmentBackup(staged);
    }
    expect(transactions.every(({ id }) => listTransactionAttachments(id).length === 1)).toBe(true);
  });

  it('enumerates attachment paths only for matching transactions in a large ledger', async () => {
    await attachTransactionImage(first.id, source, visible);
    await attachTransactionImage(second.id, source, visible);
    const candidates = [...Array.from({ length: 100_000 }, (_, i) => ({ id: `unattached-${i}` })), ...transactions];
    const list = vi.spyOn(attachmentStorage, 'listTransactionAttachments');
    try {
      await expect(exportAttachmentBackup(candidates, visible, async () => {})).resolves.toBe(2);
      expect(list.mock.calls).toEqual([[first.id], [second.id]]);
    } finally {
      list.mockRestore();
    }
  });

  it('verifies an existing shared asset once per restore preflight', async () => {
    const file = await archive();
    const [attachment] = listTransactionAttachments(first.id);
    expect(listTransactionAttachments(second.id)[0].uri).toBe(attachment.uri);
    const backup = await stageAttachmentBackup(file, transactions, visible);
    const read = vi.spyOn(File.prototype, 'bytes');
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 0, skipped: 2 });
        expect(read.mock.instances.filter((item) => item.uri === attachment.uri)).toHaveLength(1);
        read.mockClear();
      }
    } finally {
      read.mockRestore();
      discardAttachmentBackup(backup);
    }
  });

  it('repairs same-size corrupt shared bytes without replacing old links or taking another slot', async () => {
    const file = await archive();
    const [shared] = listTransactionAttachments(first.id);
    for (const { id } of transactions) {
      for (let n = 1; n < transactionAttachmentLimit; n++) {
        fs.files.set(source, Uint8Array.from([...image.slice(0, -1), 20 + n]));
        await attachTransactionImage(id, source, visible);
      }
    }
    const originalLinks = transactions.map(({ id }) => listTransactionAttachments(id));
    const corrupt = new Uint8Array(image.length);
    fs.files.set(shared.uri, corrupt);
    const backup = await stageAttachmentBackup(file, transactions, visible);
    const write = vi.fn();
    fs.write = write;
    try {
      await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 0, skipped: 2 });
      expect(write.mock.calls.map(([destination]) => destination.uri)).toEqual([shared.uri]);
      expect(fs.files.get(shared.uri)).toEqual(image);
      expect(transactions.map(({ id }) => listTransactionAttachments(id))).toEqual(originalLinks);
    } finally {
      discardAttachmentBackup(backup);
    }
  });

  it('keeps repaired links while rolling back only links created by a failed restore', async () => {
    const anchor = { id: 'retained' };
    const targets = [anchor, first, second];
    reconcileTransactionAttachments(targets);
    const existing = await attachTransactionImage(anchor.id, source, visible);
    fs.files.delete(existing.uri);
    fs.files.delete(`${existing.uri}.ready`);
    const backup = await stagedSharedArchive(targets, image);
    let links = 0;
    fs.create = (file) => {
      if (file.name.endsWith('.ref') && ++links === 2) throw new Error('disk full');
    };
    try {
      await expect(restoreAttachmentBackup(backup, visible)).rejects.toThrow('disk full');
      expect(listTransactionAttachments(anchor.id)).toEqual([existing]);
      expect(fs.files.get(existing.uri)).toEqual(image);
      expect(listTransactionAttachments(first.id)).toEqual([]);
      expect(listTransactionAttachments(second.id)).toEqual([]);
    } finally {
      discardAttachmentBackup(backup);
    }
  });

  async function stagedSharedArchive(targets, bytes) {
    const sourceFile = new File('file:///cache/fixture.dmmimages');
    const header = encodeAttachmentManifest([{
      transactionIds: targets.map(({ id }) => id), bytes: bytes.length, type: 'image/jpeg',
    }]);
    const body = Buffer.concat([header.prefix, header.manifest, bytes]);
    fs.files.set(sourceFile.uri, Buffer.concat([body, createHash('sha256').update(body).digest()]));
    return stageAttachmentBackup(sourceFile, targets, visible);
  }

  it('reads and checks one shared image once for 128 restored links', async () => {
    const targets = Array.from({ length: 128 }, (_, id) => ({ id: `line-${id}` }));
    reconcileTransactionAttachments(targets);
    const large = new Uint8Array(1 << 20);
    large.set(image);
    const backup = await stagedSharedArchive(targets, large);
    const read = vi.spyOn(File.prototype, 'bytes');
    const open = vi.spyOn(File.prototype, 'open');
    try {
      await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: targets.length, skipped: 0 });
      expect(read.mock.instances.map((file) => file.size)).toEqual([large.byteLength, large.byteLength]);
      const uris = new Set(targets.map(({ id }) => listTransactionAttachments(id)[0].uri));
      expect(uris.size).toBe(1);
      const [uri] = uris;
      expect(Buffer.from(fs.files.get(uri)).equals(Buffer.from(large))).toBe(true);
      expect(open.mock.instances.filter((file) => file.uri === backup.images[0].file.uri)).toHaveLength(2);
      expect(open.mock.instances.filter((file) => file.uri === uri)).toHaveLength(0);
    } finally {
      read.mockRestore();
      open.mockRestore();
      discardAttachmentBackup(backup);
    }
  });

  it('publishes no links if the shared body changes during its write', async () => {
    const backup = await stagedSharedArchive(transactions, image);
    fs.write = (file) => { fs.files.get(file.uri)[7] ^= 1; };
    try {
      await expect(restoreAttachmentBackup(backup, visible)).rejects.toThrow('照合');
      expect(transactions.flatMap(({ id }) => listTransactionAttachments(id))).toEqual([]);
      expect([...fs.files.keys()].some((uri) => uri.startsWith(attachmentRoot))).toBe(false);
    } finally {
      discardAttachmentBackup(backup);
    }
  });

  it('reverts failed shared restores in one sweep without deleting pre-existing links', async () => {
    const anchor = { id: 'retained' };
    const targets = Array.from({ length: 12 }, (_, id) => ({ id: `line-${id}` }));
    reconcileTransactionAttachments([anchor, ...targets]);
    const existing = await attachTransactionImage(anchor.id, source, visible);
    const backup = await stagedSharedArchive(targets, image);
    let links = 0;
    fs.create = (file) => {
      if (file.name.endsWith('.ref') && ++links === targets.length) throw new Error('disk full');
    };
    const list = vi.spyOn(Directory.prototype, 'list');
    try {
      await expect(restoreAttachmentBackup(backup, visible)).rejects.toThrow('disk full');
      expect(list.mock.instances.filter((entry) => entry.uri === attachmentRoot)).toHaveLength(1);
      expect(listTransactionAttachments(anchor.id)).toEqual([existing]);
      expect(fs.files.get(existing.uri)).toEqual(image);
      expect(targets.flatMap(({ id }) => listTransactionAttachments(id))).toEqual([]);
    } finally {
      list.mockRestore();
      discardAttachmentBackup(backup);
    }
  });

  it('still restores the original v1 archive format', async () => {
    const file = new File('file:///cache/legacy.dmmimages');
    const manifest = Buffer.from(JSON.stringify([{ transactionId: first.id, bytes: image.length, type: 'image/jpeg' }])
      .replace(/[^\x00-\x7f]/g, (ch) => '\\u' + ch.charCodeAt(0).toString(16).padStart(4, '0')), 'ascii');
    const prefix = Buffer.alloc(12);
    prefix.write('DMMIMG1\n', 'ascii');
    prefix.writeUInt32BE(manifest.length, 8);
    const body = Buffer.concat([prefix, manifest, image]);
    fs.files.set(file.uri, Buffer.concat([body, createHash('sha256').update(body).digest()]));

    const backup = await stageAttachmentBackup(file, transactions, visible);
    await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 1, skipped: 0 });
    expect(fs.files.get(listTransactionAttachments(first.id)[0].uri)).toEqual(image);
    discardAttachmentBackup(backup);
  });

  it('restores matching IDs and skips the same content on retry', async () => {
    const file = await archive();
    const [existing] = listTransactionAttachments(first.id);
    const [removed] = listTransactionAttachments(second.id);
    removeTransactionAttachment(second.id, removed.name);

    const backup = await stageAttachmentBackup(file, transactions, visible);
    await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 1, skipped: 1 });
    expect(listTransactionAttachments(first.id)).toEqual([existing]);
    expect(fs.files.get(listTransactionAttachments(second.id)[0].uri)).toEqual(image);
    await expect(restoreAttachmentBackup(backup, visible)).resolves.toEqual({ added: 0, skipped: 2 });
    discardAttachmentBackup(backup);
    expect(backup.images.some(({ file: staged }) => staged.exists)).toBe(false);
  });

  it('rejects different ledgers, truncation and corruption before changing attachments', async () => {
    const file = await archive();
    const original = fs.files.get(file.uri).slice();
    const before = listTransactionAttachments(first.id);
    await expect(stageAttachmentBackup(file, [first], visible)).rejects.toThrow('対応する取引');
    fs.files.set(file.uri, original.slice(0, -1));
    await expect(stageAttachmentBackup(file, transactions, visible)).rejects.toThrow('途中');
    const corrupt = original.slice();
    corrupt[corrupt.length - 33] ^= 0xff;
    fs.files.set(file.uri, corrupt);
    await expect(stageAttachmentBackup(file, transactions, visible)).rejects.toThrow('破損');
    expect(listTransactionAttachments(first.id)).toEqual(before);
    expect(Array.from(fs.directories).some((uri) => /\/import-/.test(uri))).toBe(false);
  });

  it('removes only its own newly added images when a later save fails', async () => {
    const file = await archive();
    for (const { id } of transactions) {
      for (const old of listTransactionAttachments(id)) removeTransactionAttachment(id, old.name);
    }
    const backup = await stageAttachmentBackup(file, transactions, visible);
    let links = 0;
    fs.create = (file) => {
      if (file.name.endsWith('.ref') && ++links === 2) throw new Error('disk full');
    };
    await expect(restoreAttachmentBackup(backup, visible)).rejects.toThrow('disk full');
    expect(transactions.flatMap(({ id }) => listTransactionAttachments(id))).toEqual([]);
    expect(file.exists).toBe(true);
    discardAttachmentBackup(backup);
  });
});
