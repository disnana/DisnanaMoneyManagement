import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  manipulate: vi.fn(), inspect: vi.fn(), remove: vi.fn(),
}));

vi.mock('expo-image-manipulator', () => ({
  ImageManipulator: { manipulate: mocks.manipulate }, SaveFormat: { JPEG: 'jpeg', PNG: 'png' },
}));
vi.mock('./localImageFiles', () => ({ inspectLocalImage: mocks.inspect, removeCachedImage: mocks.remove }));
vi.mock('./transactionAttachments', () => ({ transactionAttachmentMaxBytes: 8 * 1024 * 1024 }));

import { compressTransactionAttachment, transactionAttachmentSourceLimitMB } from './transactionAttachmentCompression';

const source = 'file:///cache/original.jpg';
const first = 'file:///cache/compressed-1.jpg';
const second = 'file:///cache/compressed-2.jpg';
const MiB = 1024 * 1024;
const active = () => true;

function renderImage(width, height, savedUri) {
  const image = { width, height, saveAsync: vi.fn().mockResolvedValue({ uri: savedUri }), release: vi.fn() };
  const context = { renderAsync: vi.fn().mockResolvedValue(image), resize: vi.fn(), release: vi.fn() };
  context.resize.mockReturnValue(context);
  mocks.manipulate.mockReturnValueOnce(context);
  return { image, context };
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
});
