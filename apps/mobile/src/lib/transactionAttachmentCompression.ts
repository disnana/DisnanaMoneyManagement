import { ImageManipulator, SaveFormat, type ImageRef } from 'expo-image-manipulator';
import { File, FileMode } from 'expo-file-system';
import { Image } from 'react-native';
import { inspectLocalImage, removeCachedImage } from './localImageFiles';
import { transactionAttachmentMaxBytes } from './transactionAttachments';
import { defaultAttachmentCompression, type AttachmentCompressionPreferences } from './transactionAttachmentCompressionPreferences';

export const transactionAttachmentSourceLimitMB = 32;
const maxSourceBytes = transactionAttachmentSourceLimitMB * 1024 * 1024;
export const transactionAttachmentLosslessMaxEdge = 4096;
export const transactionAttachmentLosslessMaxPixels = 12_500_000;
const balanced = [
  { edge: 3072, quality: 0.92 },
  { edge: 2304, quality: 0.85 },
  { edge: 1440, quality: 0.80 },
];
const presets = {
  speed: [{ edge: 2048, quality: 0.88 }],
  balanced,
  compression: [{ edge: 1600, quality: 0.76 }, { edge: 1280, quality: 0.70 }],
};

export class TransactionAttachmentCompressionError extends Error {}

type ImageSize = { width: number; height: number };

function sameSize(left: ImageSize, right: ImageSize) {
  return left.width === right.width && left.height === right.height;
}

async function losslessDimensions(uri: string): Promise<ImageSize> {
  // For a file URI Android's Image.getSize reads encoded metadata before bitmap decoding.
  const dimensions = await Image.getSize(uri);
  const { width, height } = dimensions;
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width < 1 || height < 1 ||
      Math.max(width, height) > transactionAttachmentLosslessMaxEdge || width * height > transactionAttachmentLosslessMaxPixels) {
    throw new TransactionAttachmentCompressionError('画像が可逆 PNG の解像度上限を超えています。圧縮設定を「自動」か「非可逆 JPEG」に変更するか、小さい画像を選んでください。');
  }
  return dimensions;
}

async function assertLosslessPng(uri: string, bytes: number, isActive: () => boolean) {
  const input = new File(uri).open(FileMode.ReadOnly);
  const unsupported = () => new TransactionAttachmentCompressionError('このPNGを可逆保存できませんでした。別の画像を選ぶか、圧縮設定を変更してください。');
  try {
    const prefix = await input.readBytes(33);
    if (prefix.byteLength !== 33 || new DataView(prefix.buffer, prefix.byteOffset, prefix.byteLength).getUint32(8) !== 13 ||
        String.fromCharCode(...prefix.subarray(12, 16)) !== 'IHDR') throw unsupported();
    if (prefix[24] === 16) {
      throw new TransactionAttachmentCompressionError('16ビットPNGは可逆保存できません。8ビットPNGを選ぶか、圧縮設定を変更してください。');
    }
    if (![1, 2, 4, 8].includes(prefix[24])) throw unsupported();

    let offset = 33;
    // APNG declares acTL before the first IDAT. Inspect only bounded chunk headers, skipping their payloads.
    for (let checked = 0; checked < 256 && offset + 12 <= bytes; checked++) {
      if (!isActive()) return;
      input.offset = offset;
      const chunk = await input.readBytes(8);
      if (chunk.byteLength !== 8) throw unsupported();
      const type = String.fromCharCode(...chunk.subarray(4));
      const payload = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength).getUint32(0);
      offset += payload + 12;
      if (offset > bytes) throw unsupported();
      if (type === 'IDAT') return;
      if (type === 'acTL' || type === 'fcTL' || type === 'fdAT') {
        throw new TransactionAttachmentCompressionError('アニメーションPNGは可逆保存できません。静止画像を選ぶか、圧縮設定を変更してください。');
      }
    }
    throw unsupported();
  } finally {
    input.close();
  }
}

async function encode(image: ImageRef, edge: number, format: SaveFormat, compress: number) {
  const options = { format, compress, base64: false };
  if (Math.max(image.width, image.height) <= edge) return image.saveAsync(options);

  const context = ImageManipulator.manipulate(image);
  let rendered: ImageRef | undefined;
  try {
    rendered = await context.resize(image.width >= image.height ? { width: edge } : { height: edge }).renderAsync();
    return await rendered.saveAsync(options);
  } finally {
    rendered?.release();
    context.release();
  }
}

/** Returns one complete, re-encoded cache file. The caller removes it after attaching. */
export async function compressTransactionAttachment(uri: string, isActive: () => boolean,
  preference: Readonly<AttachmentCompressionPreferences> = defaultAttachmentCompression): Promise<string | undefined> {
  if (!isActive()) return;
  const input = await inspectLocalImage(uri);
  if (input.bytes > maxSourceBytes) throw new TransactionAttachmentCompressionError(`${transactionAttachmentSourceLimitMB} MB以下の画像を選んでください。`);
  if (!isActive()) return;

  const lossless = preference.mode === 'lossless';
  const originalSize = lossless ? await losslessDimensions(uri) : undefined;
  if (!isActive()) return;
  if (lossless && input.type === 'image/png') {
    await assertLosslessPng(uri, input.bytes, isActive);
    if (!isActive()) return;
  }
  const profiles = lossless ? [{ edge: transactionAttachmentLosslessMaxEdge, quality: 1 }]
    : preference.mode === 'lossy' ? presets[preference.preset] : balanced;
  const edge = profiles[0].edge;
  // The Android loader downsamples during decoding when max dimensions are specified.
  const decode = originalSize ? ImageManipulator.manipulate(uri) : ImageManipulator.manipulate(uri, { maxWidth: edge, maxHeight: edge });
  const format = lossless || (preference.mode === 'auto' && input.type === 'image/png') ? SaveFormat.PNG : SaveFormat.JPEG;
  const outputType = format === SaveFormat.PNG ? 'image/png' : 'image/jpeg';
  let image: ImageRef | undefined;
  try {
    image = await decode.renderAsync();
    if (originalSize && !sameSize(originalSize, image) &&
      !sameSize({ width: originalSize.height, height: originalSize.width }, image)) {
      // The decoder can rotate an EXIF-oriented JPEG. Any other dimension change would resize it.
      throw new TransactionAttachmentCompressionError('画像の解像度を保って保存できませんでした。別の画像を選ぶか、圧縮設定を変更してください。');
    }
    for (const profile of profiles) {
      if (!isActive()) return;
      let outputUri: string | undefined;
      try {
        // Encoding the bitmap strips source metadata even when the original file was smaller.
        // Keep PNG lossless so line art and alpha channels remain intact.
        const output = await encode(image, profile.edge, format, format === SaveFormat.PNG ? 1 : profile.quality);
        if (output.uri === uri) throw new Error('添付画像のコピーを作成できませんでした。');
        outputUri = output.uri;
        if (!isActive()) return;
        const saved = await inspectLocalImage(outputUri);
        if (!isActive()) return;
        if (saved.type === outputType && saved.bytes <= transactionAttachmentMaxBytes && (!lossless || sameSize(output, image))) {
          const result = outputUri;
          outputUri = undefined;
          return result;
        }
      } finally {
        if (outputUri) removeCachedImage(outputUri);
      }
    }
  } finally {
    image?.release();
    decode.release();
  }
  if (lossless) {
    const limitMB = transactionAttachmentMaxBytes / (1024 * 1024);
    throw new TransactionAttachmentCompressionError(`可逆 PNG を${limitMB} MB以内で保存できませんでした。圧縮設定を「自動」か「非可逆 JPEG」に変更するか、小さい画像を選んでください。`);
  }
  throw new TransactionAttachmentCompressionError('添付できるサイズに収まるよう、別の画像を選んでください。');
}
