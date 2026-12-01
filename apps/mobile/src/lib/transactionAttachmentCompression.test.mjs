import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  manipulate: vi.fn(), inspect: vi.fn(), remove: vi.fn(), getSize: vi.fn(),
  readPreference: vi.fn(), savePreference: vi.fn(),
  readBytes: vi.fn(), close: vi.fn(),
}));

vi.mock('expo-image-manipulator', () => ({
  ImageManipulator: { manipulate: mocks.manipulate }, SaveFormat: { JPEG: 'jpeg', PNG: 'png' },
}));
vi.mock('./localImageFiles', () => ({ inspectLocalImage: mocks.inspect, removeCachedImage: mocks.remove }));
vi.mock('./transactionAttachments', () => ({ transactionAttachmentMaxBytes: 8 * 1024 * 1024 }));
vi.mock('react-native', () => ({ Image: { getSize: mocks.getSize } }));
vi.mock('expo-file-system', () => ({
  File: class { open() { return { readBytes: mocks.readBytes, close: mocks.close }; } },
  FileMode: { ReadOnly: 'read' },
}));
vi.mock('./preferences', () => ({ readPreference: mocks.readPreference, savePreference: mocks.savePreference }));

import { compressTransactionAttachment, transactionAttachmentSourceLimitMB } from './transactionAttachmentCompression';
import { readAttachmentCompressionPreferences, saveAttachmentCompressionPreferences } from './transactionAttachmentCompressionPreferences';

const source = 'file:///cache/original.jpg';
const first = 'file:///cache/compressed-1.jpg';
const second = 'file:///cache/compressed-2.jpg';
const MiB = 1024 * 1024;
const active = () => true;

function renderImage(width, height, savedUri) {
  const image = { width, height, saveAsync: vi.fn().mockResolvedValue({ uri: savedUri, width, height }), release: vi.fn() };
  const context = { renderAsync: vi.fn().mockResolvedValue(image), resize: vi.fn(), release: vi.fn() };
  context.resize.mockReturnValue(context);
  mocks.manipulate.mockReturnValueOnce(context);
  return { image, context };
}

function pngPrefix(bitDepth) {
  const bytes = new Uint8Array(33);
  bytes[11] = 13;
  bytes.set([0x49, 0x48, 0x44, 0x52], 12);
  bytes[24] = bitDepth;
  return bytes;
}

function pngChunk(type, size) {
  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setUint32(0, size);
  bytes.set(Array.from(type, (character) => character.charCodeAt(0)), 4);
  return bytes;
}

beforeEach(() => { vi.resetAllMocks(); });

describe('manual transaction image compression', () => {
  it('rewrites even an already small JPEG to avoid retaining its metadata', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 40 * 1024 })
      .mockResolvedValueOnce({ type: 'image/jpeg', bytes: 43 * 1024 });
    const { image, context } = renderImage(640, 900, first);

    await expect(compressTransactionAttachment(source, active)).resolves.toBe(first);
    expect(mocks.manipulate).toHaveBeenCalledWith(source, { maxWidth: 3072, maxHeight: 3072 });
    expect(image.saveAsync).toHaveBeenCalledWith({ format: 'jpeg', compress: 0.92, base64: false });
    expect(image.release).toHaveBeenCalledOnce();
    expect(context.release).toHaveBeenCalledOnce();
    expect(mocks.remove).not.toHaveBeenCalled();
  });

  it('keeps a large PNG lossless and scales the long edge only if the first copy is too big', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/png', bytes: 25 * MiB })
      .mockResolvedValueOnce({ type: 'image/png', bytes: 10 * MiB })
      .mockResolvedValueOnce({ type: 'image/png', bytes: 6 * MiB });
    const original = renderImage(864, 3072, first);
    const smaller = renderImage(648, 2304, second);

    await expect(compressTransactionAttachment(source, active)).resolves.toBe(second);
    expect(smaller.context.resize).toHaveBeenCalledWith({ height: 2304 });
    expect(mocks.manipulate).toHaveBeenNthCalledWith(2, original.image);
    for (const { image, context } of [original, smaller]) {
      expect(image.saveAsync).toHaveBeenCalledWith({ format: 'png', compress: 1, base64: false });
      expect(image.release).toHaveBeenCalledOnce();
      expect(context.release).toHaveBeenCalledOnce();
    }
    expect(mocks.remove.mock.calls).toEqual([[first]]);
  });

  it('rejects an oversized source before starting the native decoder', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: transactionAttachmentSourceLimitMB * MiB + 1 });

    await expect(compressTransactionAttachment(source, active)).rejects.toThrow('32 MB');
    expect(mocks.manipulate).not.toHaveBeenCalled();
    expect(mocks.remove).not.toHaveBeenCalled();
  });

  it('discards a cache copy when the screen closes during encoding', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 4 * MiB });
    const { context, image } = renderImage(640, 900, first);
    let mounted = true;
    image.saveAsync.mockImplementationOnce(async () => { mounted = false; return { uri: first }; });

    await expect(compressTransactionAttachment(source, () => mounted)).resolves.toBeUndefined();
    expect(mocks.remove.mock.calls).toEqual([[first]]);
    expect(image.release).toHaveBeenCalledOnce();
    expect(context.release).toHaveBeenCalledOnce();
  });

  it('discards a generated file if it cannot be inspected', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 4 * MiB }).mockRejectedValueOnce(new Error('file lost'));
    const { context, image } = renderImage(640, 900, first);

    await expect(compressTransactionAttachment(source, active)).rejects.toThrow('file lost');
    expect(mocks.remove.mock.calls).toEqual([[first]]);
    expect(image.release).toHaveBeenCalledOnce();
    expect(context.release).toHaveBeenCalledOnce();
  });

  it.each([['speed', 2048, 0.88], ['balanced', 3072, 0.92], ['compression', 1600, 0.76]])(
    'uses the %s dimensions and quality for explicit JPEG output', async (preset, edge, quality) => {
      mocks.inspect.mockResolvedValueOnce({ type: 'image/png', bytes: 5 * MiB })
        .mockResolvedValueOnce({ type: 'image/jpeg', bytes: 2 * MiB });
      const { image } = renderImage(edge, Math.floor(edge / 2), first);

      await expect(compressTransactionAttachment(source, active, { mode: 'lossy', preset })).resolves.toBe(first);
      expect(mocks.manipulate).toHaveBeenCalledWith(source, { maxWidth: edge, maxHeight: edge });
      expect(image.saveAsync).toHaveBeenCalledWith({ format: 'jpeg', compress: quality, base64: false });
      expect(mocks.getSize).not.toHaveBeenCalled();
    },
  );

  it.each([
    ['speed', [[2048, 0.88]]],
    ['balanced', [[3072, 0.92], [2304, 0.85], [1440, 0.80]]],
    ['compression', [[1600, 0.76], [1280, 0.70]]],
  ])('bounds the %s attempts and discards each oversized result', async (preset, profiles) => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 10 * MiB });
    const results = profiles.map(([edge], index) => {
      const uri = `file:///cache/oversized-${index}.jpg`;
      mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 8 * MiB + 1 });
      return { uri, ...renderImage(edge, Math.floor(edge / 2), uri) };
    });

    await expect(compressTransactionAttachment(source, active, { mode: 'lossy', preset }))
      .rejects.toThrow('添付できるサイズに収まるよう');

    const initialEdge = profiles[0][0];
    expect(mocks.manipulate).toHaveBeenCalledTimes(profiles.length);
    expect(mocks.manipulate).toHaveBeenNthCalledWith(1, source, { maxWidth: initialEdge, maxHeight: initialEdge });
    expect(mocks.inspect).toHaveBeenCalledTimes(profiles.length + 1);
    expect(results[0].context.resize).not.toHaveBeenCalled();
    for (const [index, { image, context }] of results.entries()) {
      const [edge, quality] = profiles[index];
      if (index > 0) {
        expect(mocks.manipulate).toHaveBeenNthCalledWith(index + 1, results[0].image);
        expect(context.resize).toHaveBeenCalledExactlyOnceWith({ width: edge });
      }
      expect(image.saveAsync).toHaveBeenCalledExactlyOnceWith({ format: 'jpeg', compress: quality, base64: false });
    }
    expect(mocks.remove.mock.calls).toEqual(results.map(({ uri }) => [uri]));
  });

  it('uses PNG without resizing for a safe JPEG, including EXIF rotation', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 5 * MiB })
      .mockResolvedValueOnce({ type: 'image/png', bytes: 6 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width: 4032, height: 3024 });
    const { image, context } = renderImage(3024, 4032, first);

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'compression' })).resolves.toBe(first);
    expect(mocks.getSize).toHaveBeenCalledWith(source);
    expect(mocks.manipulate).toHaveBeenCalledExactlyOnceWith(source);
    expect(image.saveAsync).toHaveBeenCalledExactlyOnceWith({ format: 'png', compress: 1, base64: false });
    expect(context.resize).not.toHaveBeenCalled();
  });

  it('allows static eight-bit PNGs in lossless mode after checking the raw headers', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/png', bytes: 4 * MiB })
      .mockResolvedValueOnce({ type: 'image/png', bytes: 4 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width: 600, height: 800 });
    mocks.readBytes.mockResolvedValueOnce(pngPrefix(8)).mockResolvedValueOnce(pngChunk('tEXt', 12))
      .mockResolvedValueOnce(pngChunk('IDAT', 1024));
    const { context } = renderImage(600, 800, first);

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'balanced' })).resolves.toBe(first);
    expect(mocks.readBytes.mock.calls).toEqual([[33], [8], [8]]);
    expect(mocks.close).toHaveBeenCalledOnce();
    expect(context.resize).not.toHaveBeenCalled();
  });

  it.each([
    [16, 'IDAT', '16ビットPNG'],
    [8, 'acTL', 'アニメーションPNG'],
  ])('rejects bit depth %d and chunk %s when preservation is unsafe', async (depth, type, message) => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/png', bytes: 4 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width: 600, height: 800 });
    mocks.readBytes.mockResolvedValueOnce(pngPrefix(depth)).mockResolvedValueOnce(pngChunk(type, 8));

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'balanced' })).rejects.toThrow(message);
    expect(mocks.manipulate).not.toHaveBeenCalled();
    expect(mocks.close).toHaveBeenCalledOnce();
  });

  it.each([[4097, 800], [4000, 4000]])('rejects lossless dimensions %dx%d before decoding', async (width, height) => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/png', bytes: 5 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width, height });

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'balanced' }))
      .rejects.toThrow('解像度上限');
    expect(mocks.manipulate).not.toHaveBeenCalled();
  });

  it('refuses a decoded image that lost resolution instead of claiming lossless output', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 5 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width: 4032, height: 3024 });
    const { image, context } = renderImage(2016, 1512, first);

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'balanced' }))
      .rejects.toThrow('解像度を保って保存できません');
    expect(image.saveAsync).not.toHaveBeenCalled();
    expect(image.release).toHaveBeenCalledOnce();
    expect(context.release).toHaveBeenCalledOnce();
  });

  it('discards an oversized lossless output with no fallback to resize or JPEG', async () => {
    mocks.inspect.mockResolvedValueOnce({ type: 'image/jpeg', bytes: 5 * MiB })
      .mockResolvedValueOnce({ type: 'image/png', bytes: 9 * MiB });
    mocks.getSize.mockResolvedValueOnce({ width: 4000, height: 3000 });
    const { image, context } = renderImage(4000, 3000, first);

    await expect(compressTransactionAttachment(source, active, { mode: 'lossless', preset: 'speed' }))
      .rejects.toThrow('可逆 PNG を8 MB以内で保存できません');
    expect(mocks.remove.mock.calls).toEqual([[first]]);
    expect(image.saveAsync).toHaveBeenCalledOnce();
    expect(context.resize).not.toHaveBeenCalled();
  });
});

describe('device attachment compression settings', () => {
  it('keeps automatic balance when missing or unreadable and accepts only supported values', () => {
    mocks.readPreference.mockReturnValueOnce(null).mockReturnValueOnce('invalid').mockReturnValueOnce('{"mode":["lossless"],"preset":"other"}');
    for (let trial = 0; trial < 3; trial++) {
      expect(readAttachmentCompressionPreferences()).toEqual({ mode: 'auto', preset: 'balanced' });
    }
    mocks.readPreference.mockReturnValue('{"mode":"lossy","preset":"compression"}');
    expect(readAttachmentCompressionPreferences()).toEqual({ mode: 'lossy', preset: 'compression' });
  });

  it('saves the mode and preset in one device preference', () => {
    mocks.savePreference.mockReturnValue(true);
    expect(saveAttachmentCompressionPreferences({ mode: 'lossless', preset: 'speed' })).toBe(true);
    expect(mocks.savePreference).toHaveBeenCalledExactlyOnceWith('dmm_attachment_compression', '{"mode":"lossless","preset":"speed"}');
  });
});
