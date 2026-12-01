import { beforeEach, describe, expect, it, vi } from 'vitest';

const device = vi.hoisted(() => ({
  readBytes: vi.fn(), writeBytes: vi.fn(), openSource: vi.fn(), closeSource: vi.fn(), closeOutput: vi.fn(),
  create: vi.fn(), remove: vi.fn(), bytesWritten: 0,
}));

vi.mock('expo-file-system', () => {
  class File {
    constructor(...parts) { this.uri = parts.join('/'); }
    create() { device.create(this.uri); }
    get size() { return device.bytesWritten; }
    open(mode) {
      if (mode === 'read') {
        device.openSource(this.uri);
        return { readBytes: device.readBytes, close: device.closeSource };
      }
      return { writeBytes: device.writeBytes, close: device.closeOutput };
    }
  }
  return { File, FileMode: { ReadOnly: 'read', WriteOnly: 'write' }, Paths: { cache: 'file:///cache' } };
});
vi.mock('./transactionAttachmentCompression', () => ({
  TransactionAttachmentCompressionError: class extends Error {},
  transactionAttachmentSourceLimitMB: 32,
}));
vi.mock('./localImageFiles', async (importOriginal) => ({
  ...await importOriginal(), removeCachedImage: device.remove,
}));

import { stagePickedTransactionImage } from './transactionAttachmentPickerCache';

const uri = 'content://example.documents/document/photo';
const active = () => true;
const limit = 32 * 1024 * 1024;
const jpegHeader = Uint8Array.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
const pngHeader = Uint8Array.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

beforeEach(() => {
  vi.resetAllMocks();
  device.bytesWritten = 0;
  device.writeBytes.mockImplementation(async (bytes) => { device.bytesWritten += bytes.byteLength; });
});

function seekableProvider(totalBytes, prefix) {
  let position = 0;
  const reusableChunk = new Uint8Array(128 * 1024);
  device.readBytes.mockImplementation(async (request) => {
    const length = Math.min(totalBytes - position, request);
    const bytes = position === 0 ? prefix : reusableChunk.subarray(0, length);
    position += bytes.length;
    return bytes;
  });
}

describe('manual attachment picker cache', () => {
  it('copies a seekable SAF file up to the exact limit without needing provider size metadata', async () => {
    seekableProvider(limit, pngHeader);

    const output = await stagePickedTransactionImage({ uri }, active);
    expect(output).toMatch(/^file:\/\/\/cache\/attachment-input-[a-z0-9-]+\.png$/);
    expect(device.openSource).toHaveBeenCalledExactlyOnceWith(uri);
    expect(device.bytesWritten).toBe(limit);
    expect(device.readBytes).toHaveBeenLastCalledWith(1);
    expect(Math.max(...device.readBytes.mock.calls.map(([count]) => count))).toBe(128 * 1024);
    expect(device.remove).not.toHaveBeenCalled();
    expect(device.closeSource).toHaveBeenCalledOnce();
    expect(device.closeOutput).toHaveBeenCalledOnce();
  });

  it('never writes past the limit and removes the partial copy when metadata understates its size', async () => {
    seekableProvider(limit + 1, jpegHeader);

    await expect(stagePickedTransactionImage({ uri, size: 8 }, active)).rejects.toThrow('32 MB');
    expect(device.bytesWritten).toBeLessThanOrEqual(limit);
    expect(device.remove).toHaveBeenCalledExactlyOnceWith(device.create.mock.calls[0][0]);
    expect(device.closeSource).toHaveBeenCalledOnce();
    expect(device.closeOutput).toHaveBeenCalledOnce();
  });

  it('rejects an oversized hint before opening the provider', async () => {
    await expect(stagePickedTransactionImage({ uri, size: limit + 1 }, active)).rejects.toThrow('32 MB');
    expect(device.openSource).not.toHaveBeenCalled();
    expect(device.create).not.toHaveBeenCalled();
  });

  it('checks file signatures instead of trusting the chosen provider type', async () => {
    seekableProvider(20, new Uint8Array(8));

    await expect(stagePickedTransactionImage({ uri }, active)).rejects.toThrow('JPEGまたはPNG');
    expect(device.create).not.toHaveBeenCalled();
    expect(device.closeSource).toHaveBeenCalledOnce();
  });

  it('removes a partial copy if the screen closes in the middle of a provider read', async () => {
    let mounted = true;
    device.readBytes.mockResolvedValueOnce(jpegHeader).mockImplementationOnce(async () => {
      mounted = false;
      return new Uint8Array(16);
    });

    await expect(stagePickedTransactionImage({ uri }, () => mounted)).resolves.toBeUndefined();
    expect(device.bytesWritten).toBe(8);
    expect(device.remove).toHaveBeenCalledExactlyOnceWith(device.create.mock.calls[0][0]);
    expect(device.closeSource).toHaveBeenCalledOnce();
    expect(device.closeOutput).toHaveBeenCalledOnce();
  });

  it('reports a non-seekable provider and never falls back to an unrestricted copy', async () => {
    device.readBytes.mockRejectedValueOnce(new Error('ESPIPE'));

    await expect(stagePickedTransactionImage({ uri }, active)).rejects.toThrow('端末に保存した画像');
    expect(device.create).not.toHaveBeenCalled();
    expect(device.closeSource).toHaveBeenCalledOnce();
  });
});
