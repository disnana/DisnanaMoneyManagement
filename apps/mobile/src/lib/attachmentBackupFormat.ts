import type { LocalImageMimeType } from './localImageFiles';

export type ArchivedImage = { bytes: number; type: LocalImageMimeType };
export type ArchivedAsset = ArchivedImage & { transactionIds: string[] };

const magic = Uint8Array.of(68, 77, 77, 73, 77, 71, 50, 10); // DMMIMG2\n
const versionOffset = 6;
export const attachmentBackupManifestLimit = 1024 * 1024;
export const attachmentBackupImageLimit = 1024;
export const attachmentBackupLinkLimit = 4096;
export const attachmentBackupSizeLimit = 128 * 1024 * 1024;
export const attachmentBackupPrefixBytes = magic.length + 4;
export const attachmentBackupDigestBytes = 32;

export class AttachmentBackupError extends Error {}

export function attachmentBackupHeader(prefix: Uint8Array) {
  const version = prefix[versionOffset] === 49 ? 1 : 2;
  if (prefix.length !== attachmentBackupPrefixBytes ||
      !magic.every((byte, i) => prefix[i] === (i === versionOffset ? 48 + version : byte))) {
    throw new AttachmentBackupError('添付画像バックアップを選んでください。');
  }
  const length = new DataView(prefix.buffer, prefix.byteOffset, prefix.byteLength).getUint32(magic.length);
  if (length < 2 || length > attachmentBackupManifestLimit) throw new AttachmentBackupError('バックアップの形式が正しくありません。');
  return { version, length } as const;
}

export function attachmentManifest(value: unknown, version: 1 | 2, imageLimit: number, perTransactionLimit: number): ArchivedAsset[] {
  if (!Array.isArray(value) || value.length === 0 || value.length > attachmentBackupImageLimit) {
    throw new AttachmentBackupError('バックアップ内の画像枚数が正しくありません（1,024枚まで）。');
  }
  let total = 0;
  let links = 0;
  const counts = new Map<string, number>();
  return value.map((item: (Partial<ArchivedImage> & { transactionId?: unknown; transactionIds?: unknown }) | null) => {
    const ids = version === 1 ? [item?.transactionId] : item?.transactionIds;
    const bytes = item?.bytes;
    const type = item?.type;
    if (!Array.isArray(ids) || !ids.length || ids.length > attachmentBackupLinkLimit - links ||
        typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes < 8 || bytes > imageLimit ||
        (type !== 'image/jpeg' && type !== 'image/png')) {
      throw new AttachmentBackupError('バックアップ内の添付画像情報が正しくありません。');
    }
    total += bytes;
    if (total > attachmentBackupSizeLimit) {
      throw new AttachmentBackupError('バックアップ内の画像が上限を超えています（合計128 MBまで）。');
    }
    links += ids.length;
    const transactionIds = new Set<string>();
    for (const id of ids) {
      if (typeof id !== 'string' || id.length === 0 || id.length > 1024 || transactionIds.has(id)) {
        throw new AttachmentBackupError('バックアップ内の取引IDが正しくありません。');
      }
      const count = (counts.get(id) ?? 0) + 1;
      if (count > perTransactionLimit) throw new AttachmentBackupError('1取引あたりの添付画像が上限を超えています。');
      transactionIds.add(id);
      counts.set(id, count);
    }
    return { transactionIds: [...transactionIds], bytes, type };
  });
}

export function encodeAttachmentJson(value: string | readonly ArchivedAsset[] | ArchivedAsset) {
  // ASCII JSON avoids dependence on a platform UTF-8 decoder and preserves imported IDs verbatim.
  return JSON.stringify(value).replace(/[\u007f-\uffff]/g, (character) => {
    return '\\u' + character.charCodeAt(0).toString(16).padStart(4, '0');
  });
}

export function encodeAttachmentManifest(assets: readonly ArchivedAsset[]) {
  const json = encodeAttachmentJson(assets);
  if (json.length > attachmentBackupManifestLimit) throw new AttachmentBackupError('バックアップ内の添付画像情報が大きすぎます。');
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
