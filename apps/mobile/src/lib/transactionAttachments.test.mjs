import { createHash } from 'node:crypto';
import { File } from 'expo-file-system';
import * as attachmentStorage from './transactionAttachments';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const fs = vi.hoisted(() => ({ files: new Map(), directories: new Set(), copy: undefined }));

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
    async copy(target) {
      fs.files.set(target.uri, fs.files.get(this.uri).slice());
      await fs.copy?.(target);
    }
    create() { fs.files.set(this.uri, new Uint8Array()); }
    delete() { fs.files.delete(this.uri); }
  }

  return { Directory, File, FileMode: { ReadOnly: 'r', WriteOnly: 'w' }, Paths: { document: 'file:///documents', cache: 'file:///cache' } };
});

import {
  attachTransactionImage, listTransactionAttachments, reconcileTransactionAttachments,
  removeTransactionAttachment, transactionAttachmentLimit, transactionAttachmentMaxBytes,
} from './transactionAttachments';
import {
  discardAttachmentBackup, exportAttachmentBackup, restoreAttachmentBackup, stageAttachmentBackup,
} from './transactionAttachmentBackup';

const source = 'file:///cache/photo.jpg';
const image = Uint8Array.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
const visible = () => true;

beforeEach(() => {
  fs.files.clear();
  fs.files.set(source, image);
  fs.directories.clear();
  fs.directories.add('file:///documents');
  fs.directories.add('file:///cache');
  fs.copy = undefined;
  reconcileTransactionAttachments(['../../different/取引', 'retained', 'deleted', 'other', 'id'].map((id) => ({ id })));
});

describe('transaction image attachments', () => {
  it('copies a checked image into a transaction-scoped private directory and removes only that image', async () => {
    const importedId = '../../different/取引';
    await attachTransactionImage(importedId, source, visible);
    await attachTransactionImage('other', source, visible);

    const [attachment] = listTransactionAttachments(importedId);
    expect(attachment.uri).toMatch(/^file:\/\/\/documents\/transaction-images\/[0-9a-f]{64}\/[a-z0-9-]+\.jpg$/);
    expect(fs.files.get(attachment.uri)).toEqual(image);
    removeTransactionAttachment(importedId, '../../photo.jpg');
    expect(listTransactionAttachments(importedId)).toHaveLength(1);

    removeTransactionAttachment(importedId, attachment.name);
    expect(listTransactionAttachments(importedId)).toEqual([]);
    expect(listTransactionAttachments('other')).toHaveLength(1);
    expect(fs.files.has(source)).toBe(true);
  });

  it('does not publish a partial copy or keep it after an edit loses its active transaction', async () => {
    fs.copy = () => {
      expect(listTransactionAttachments('id')).toEqual([]);
      throw new Error('disk full');
    };
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('disk full');
    expect([...fs.files.keys()]).toEqual([source]);

    let active = true;
    fs.copy = () => { active = false; };
    await attachTransactionImage('id', source, () => active);
    expect(listTransactionAttachments('id')).toEqual([]);
    expect([...fs.files.keys()]).toEqual([source]);

    // The route can still be mounted when an asynchronous copy completes after a deletion.
    fs.copy = () => { reconcileTransactionAttachments([], { updatedId: 'id' }); };
    await attachTransactionImage('id', source, visible);
    expect([...fs.files.keys()]).toEqual([source]);
  });

  it('rejects fake and oversized images and enforces the per-transaction count', async () => {
    fs.files.set(source, new Uint8Array(8));
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('JPEG');
    fs.files.set(source, new Uint8Array(transactionAttachmentMaxBytes + 1));
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('8 MB');

    fs.files.set(source, image);
    for (let index = 0; index < transactionAttachmentLimit; index++) {
      await attachTransactionImage('id', source, visible);
    }
    await expect(attachTransactionImage('id', source, visible)).rejects.toThrow('枚まで');
    expect(listTransactionAttachments('id')).toHaveLength(transactionAttachmentLimit);
  });

  it('preserves images for surviving transactions and removes orphan and abandoned files', async () => {
    await attachTransactionImage('deleted', source, visible);
    await attachTransactionImage('retained', source, visible);
    const [retained] = listTransactionAttachments('retained');
    const directory = retained.uri.slice(0, retained.uri.lastIndexOf('/'));
    fs.files.set(`${directory}/a-1234567890.jpg`, image.slice(0, 2));
    fs.files.set(`${directory}/b-1234567890.jpg.ready`, new Uint8Array());

    reconcileTransactionAttachments([{ id: 'retained' }], { startup: true });
    expect([...fs.files.keys()]).toEqual([source, retained.uri, `${retained.uri}.ready`]);
    reconcileTransactionAttachments([], { updatedId: 'retained' });
    expect([...fs.files.keys()]).toEqual([source]);
  });
});

describe('attachment backup', () => {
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
    const list = vi.spyOn(attachmentStorage, 'listTransactionAttachments')
      .mockReturnValue([{ uri: source, name: 'canonical.jpg' }]);
    let file;
    try {
      await expect(exportAttachmentBackup(transactions, visible, (saved) => { file = saved; })).resolves.toBe(2);
    } finally {
      list.mockRestore();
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
    let copies = 0;
    fs.copy = () => {
      if (++copies === 2) throw new Error('disk full');
    };
    await expect(restoreAttachmentBackup(backup, visible)).rejects.toThrow('disk full');
    expect(transactions.flatMap(({ id }) => listTransactionAttachments(id))).toEqual([]);
    expect(file.exists).toBe(true);
    discardAttachmentBackup(backup);
  });
});
