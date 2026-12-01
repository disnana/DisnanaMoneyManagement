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
    open() { return { readBytes: (size) => fs.files.get(this.uri).slice(0, size), close: () => {} }; }
    async copy(target) {
      fs.files.set(target.uri, fs.files.get(this.uri).slice());
      await fs.copy?.(target);
    }
    create() { fs.files.set(this.uri, new Uint8Array()); }
    delete() { fs.files.delete(this.uri); }
  }

  return { Directory, File, Paths: { document: 'file:///documents' } };
});

import {
  attachTransactionImage, listTransactionAttachments, reconcileTransactionAttachments,
  removeTransactionAttachment, transactionAttachmentLimit, transactionAttachmentMaxBytes,
} from './transactionAttachments';

const source = 'file:///cache/photo.jpg';
const image = Uint8Array.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
const visible = () => true;

beforeEach(() => {
  fs.files.clear();
  fs.files.set(source, image);
  fs.directories.clear();
  fs.directories.add('file:///documents');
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
