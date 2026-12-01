import { ImageManipulator, SaveFormat, type ImageRef } from 'expo-image-manipulator';
import { inspectLocalImage, removeCachedImage } from './localImageFiles';
import { transactionAttachmentMaxBytes } from './transactionAttachments';

export const transactionAttachmentSourceLimitMB = 32;
const maxSourceBytes = transactionAttachmentSourceLimitMB * 1024 * 1024;
const profiles = [
  { edge: 3072, quality: 0.92 },
  { edge: 2304, quality: 0.85 },
  { edge: 1440, quality: 0.80 },
];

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
export async function compressTransactionAttachment(uri: string, isActive: () => boolean): Promise<string | undefined> {
  if (!isActive()) return;
  const input = await inspectLocalImage(uri);
  if (input.bytes > maxSourceBytes) throw new Error(`${transactionAttachmentSourceLimitMB} MB以下の画像を選んでください。`);
  if (!isActive()) return;

  // The Android loader downsamples while decoding instead of retaining a full camera bitmap.
  const edge = profiles[0].edge;
  const decode = ImageManipulator.manipulate(uri, { maxWidth: edge, maxHeight: edge });
  const format = input.type === 'image/png' ? SaveFormat.PNG : SaveFormat.JPEG;
  let image: ImageRef | undefined;
  try {
    image = await decode.renderAsync();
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
        if (saved.type === input.type && saved.bytes <= transactionAttachmentMaxBytes) {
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
  throw new Error('添付できるサイズに収まるよう、別の画像を選んでください。');
}
