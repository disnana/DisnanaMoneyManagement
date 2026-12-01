import type { LocalImageMimeType } from './localImageFiles';

export type ArchivedImage = { transactionId: string; bytes: number; type: LocalImageMimeType };

const magic = Uint8Array.of(68, 77, 77, 73, 77, 71, 49, 10); // DMMIMG1\n
const manifestLimit = 1024 * 1024;
export const attachmentBackupImageLimit = 1024;
export const attachmentBackupSizeLimit = 128 * 1024 * 1024;
export const attachmentBackupPrefixBytes = magic.length + 4;
export const attachmentBackupDigestBytes = 32;

export class AttachmentBackupError extends Error {}

export function headerLength(prefix: Uint8Array) {
  if (prefix.length !== attachmentBackupPrefixBytes || !magic.every((byte, i) => prefix[i] === byte)) {
    throw new AttachmentBackupError('添付画像バックアップを選んでください。');
  }
  const length = new DataView(prefix.buffer, prefix.byteOffset, prefix.byteLength).getUint32(magic.length);
  if (length < 2 || length > manifestLimit) throw new AttachmentBackupError('バックアップの形式が正しくありません。');
  return length;
}

export function attachmentManifest(value: unknown, imageLimit: number, perTransactionLimit: number): ArchivedImage[] {
  if (!Array.isArray(value) || value.length === 0 || value.length > attachmentBackupImageLimit) {
    throw new AttachmentBackupError('バックアップ内の画像枚数が正しくありません（1,024枚まで）。');
  }
  let total = 0;
  const counts = new Map<string, number>();
  return value.map((item: Partial<ArchivedImage> | null) => {
    const id = item?.transactionId;
    const bytes = item?.bytes;
    const type = item?.type;
    if (typeof id !== 'string' || id.length === 0 || id.length > 1024 ||
        typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes < 8 || bytes > imageLimit ||
        (type !== 'image/jpeg' && type !== 'image/png')) {
      throw new AttachmentBackupError('バックアップ内の添付画像情報が正しくありません。');
    }
    total += bytes;
    const count = (counts.get(id) ?? 0) + 1;
    if (total > attachmentBackupSizeLimit || count > perTransactionLimit) {
      throw new AttachmentBackupError('バックアップ内の画像が上限を超えています（合計128 MBまで）。');
    }
    counts.set(id, count);
    return { transactionId: id, bytes, type };
  });
}

export function encodeAttachmentManifest(images: readonly ArchivedImage[]) {
  // ASCII JSON avoids dependence on a platform UTF-8 decoder and preserves imported IDs verbatim.
  const json = JSON.stringify(images).replace(/[\u007f-\uffff]/g, (character) => {
    return '\\u' + character.charCodeAt(0).toString(16).padStart(4, '0');
  });
  if (json.length > manifestLimit) throw new AttachmentBackupError('バックアップ内の添付画像情報が大きすぎます。');
  const prefix = new Uint8Array(attachmentBackupPrefixBytes);
  prefix.set(magic);
  new DataView(prefix.buffer).setUint32(magic.length, json.length);
  return { prefix, manifest: Uint8Array.from(json, (character) => character.charCodeAt(0)) };
}

export function decodeAttachmentManifest(bytes: Uint8Array): unknown {
  let json = '';
  for (let offset = 0; offset < bytes.length; offset += 4096) {
    const part = bytes.subarray(offset, offset + 4096);
    if (part.some((byte) => byte > 127)) throw new AttachmentBackupError('バックアップの形式が正しくありません。');
    json += String.fromCharCode(...part);
  }
  try {
    return JSON.parse(json);
  } catch {
    throw new AttachmentBackupError('バックアップの形式が正しくありません。');
  }
}
