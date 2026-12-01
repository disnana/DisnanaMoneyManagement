import type { DocumentPickerAsset } from 'expo-document-picker';
import { File, FileMode, Paths, type FileHandle } from 'expo-file-system';
import { localImageMimeType, removeCachedImage } from './localImageFiles';
import { TransactionAttachmentCompressionError, transactionAttachmentSourceLimitMB } from './transactionAttachmentCompression';

const maxBytes = transactionAttachmentSourceLimitMB * 1024 * 1024;
const chunkBytes = 128 * 1024;

function fileTooLarge() {
  return new TransactionAttachmentCompressionError(`${transactionAttachmentSourceLimitMB} MB以下の画像を選んでください。`);
}

function providerFileUnavailable() {
  return new TransactionAttachmentCompressionError('この場所から画像を読み込めませんでした。端末に保存した画像を「ファイル」から選んでください。');
}

function openSource(uri: string) {
  try {
    return new File(uri).open(FileMode.ReadOnly);
  } catch {
    throw providerFileUnavailable();
  }
}

async function readChunk(source: FileHandle, length: number) {
  try {
    return await source.readBytes(length);
  } catch {
    // Expo can read SAF descriptors that support seeking. Some providers expose only a pipe.
    // A full-buffer fallback would bypass the upload size budget.
    throw providerFileUnavailable();
  }
}

/** Owns the cache copy. The caller removes a returned URI after processing it. */
export async function stagePickedTransactionImage(asset: Pick<DocumentPickerAsset, 'uri' | 'size'>, isActive: () => boolean): Promise<string | undefined> {
  if (!isActive()) return;
  if (asset.size !== undefined && asset.size > maxBytes) throw fileTooLarge();
  const source = openSource(asset.uri);
  let cacheUri: string | undefined;
  let completed = false;
  try {
    const header = await readChunk(source, 8);
    if (!isActive()) return;
    const mime = localImageMimeType(header);
    if (header.byteLength !== 8 || !mime) {
      throw new TransactionAttachmentCompressionError('JPEGまたはPNGの画像を選んでください。');
    }

    const suffix = mime === 'image/jpeg' ? 'jpg' : 'png';
    const unique = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
    const cache = new File(Paths.cache, `attachment-input-${unique}.${suffix}`);
    cache.create();
    cacheUri = cache.uri;
    const output = cache.open(FileMode.WriteOnly);
    let written = header.byteLength;
    try {
      await output.writeBytes(header);
      while (isActive()) {
        // Read at most one extra byte to distinguish an exact-limit EOF from overflow.
        const chunk = await readChunk(source, Math.min(chunkBytes, maxBytes - written + 1));
        if (!isActive()) return;
        if (chunk.byteLength === 0) break;
        if (chunk.byteLength > maxBytes - written) throw fileTooLarge();
        await output.writeBytes(chunk);
        written += chunk.byteLength;
      }
    } finally {
      output.close();
    }
    if (!isActive()) return;
    if (cache.size !== written) throw new Error('添付用の画像を保存できませんでした。');
    completed = true;
    return cacheUri;
  } finally {
    try {
      source.close();
    } catch {
      // A provider can revoke its descriptor while the picker is being dismissed.
    }
    if (cacheUri && !completed) removeCachedImage(cacheUri);
  }
}
