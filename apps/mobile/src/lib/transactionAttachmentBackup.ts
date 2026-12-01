import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { Directory, File, FileMode, Paths, type FileHandle } from 'expo-file-system';
import {
  AttachmentBackupError, attachmentBackupDigestBytes, attachmentBackupHeader, attachmentBackupImageLimit,
  attachmentBackupLinkLimit, attachmentBackupPrefixBytes, attachmentBackupSizeLimit,
  attachmentManifest, decodeAttachmentManifest, encodeAttachmentManifest, type ArchivedAsset, type ArchivedImage,
} from './attachmentBackupFormat';
import { inspectLocalImage, localImageMimeType } from './localImageFiles';
import {
  attachTransactionImage, listTransactionAttachments, removeTransactionAttachment,
  transactionAttachmentLimit, transactionAttachmentMaxBytes, transactionAttachmentsAvailable,
} from './transactionAttachments';

type StagedImage = { transactionId: string; file: File; digest: string };
type Transactions = readonly { id: string }[];
export type StagedAttachmentBackup = { directory: Directory; images: readonly StagedImage[] };

const chunkBytes = 256 * 1024;
const cacheLifetime = 2 * 24 * 60 * 60 * 1000;
const activeCache = new Set<string>();

const cacheRoot = () => new Directory(Paths.cache, 'transaction-image-backups');

function newCacheDirectory(kind: 'export' | 'import') {
  const root = cacheRoot();
  root.create({ idempotent: true, intermediates: true });
  const now = Date.now();
  for (const entry of root.list()) {
    const stamp = /^(?:export|import)-(\d{13})-[a-z0-9]+$/.exec(entry.name)?.[1];
    if (entry instanceof Directory && stamp && now - Number(stamp) > cacheLifetime && !activeCache.has(entry.uri)) {
      deleteCacheDirectory(entry);
    }
  }
  const directory = new Directory(root, `${kind}-${now}-${Math.random().toString(36).slice(2)}`);
  directory.create();
  activeCache.add(directory.uri);
  return directory;
}

function deleteCacheDirectory(directory: Directory) {
  activeCache.delete(directory.uri);
  try { if (directory.exists) directory.delete(); }
  catch { /* The operating system may already have removed the cache directory. */ }
}

async function readExactly(reader: FileHandle, length: number) {
  const bytes = new Uint8Array(length);
  let offset = 0;
  while (offset < bytes.length) {
    const part = await reader.readBytes(bytes.length - offset);
    if (!part.length) throw new AttachmentBackupError('バックアップまたは画像のデータが途中で途切れています。');
    bytes.set(part, offset);
    offset += part.length;
  }
  return bytes;
}

async function readImage(reader: FileHandle, image: ArchivedImage, handleChunk: (part: Uint8Array) => void | Promise<void>) {
  for (let offset = 0; offset < image.bytes; offset += chunkBytes) {
    const part = await readExactly(reader, Math.min(chunkBytes, image.bytes - offset));
    if (offset === 0 && localImageMimeType(part) !== image.type) {
      throw new AttachmentBackupError('画像の形式がバックアップの情報と一致しません。');
    }
    await handleChunk(part);
  }
}

async function readLocalImage(file: File, image: ArchivedImage, handleChunk: (part: Uint8Array) => void | Promise<void>) {
  const reader = file.open(FileMode.ReadOnly);
  try {
    await readImage(reader, image, handleChunk);
    if ((await reader.readBytes(1)).length) throw new AttachmentBackupError('画像が変更されました。もう一度お試しください。');
  } finally {
    reader.close();
  }
}

async function storedFileDigest(uri: string) {
  const file = new File(uri);
  if (file.size > transactionAttachmentMaxBytes) throw new AttachmentBackupError('添付画像が8 MBを超えています。');
  const details = await inspectLocalImage(uri);
  const digest = sha256.create();
  await readLocalImage(file, details, (bytes) => { digest.update(bytes); });
  return bytesToHex(digest.digest());
}

function requireActive(active: () => boolean) {
  if (!active()) throw new AttachmentBackupError('取引が変更されたか画面が閉じられました。もう一度お試しください。');
}

export async function exportAttachmentBackup(transactions: Transactions, active: () => boolean, share: (file: File) => Promise<void>) {
  if (!transactionAttachmentsAvailable) throw new AttachmentBackupError('添付画像バックアップはAndroidで利用できます。');
  const entries = new Map<string, { file: File; image: ArchivedAsset }>();
  let total = 0;
  let linkCount = 0;
  for (const transactionId of new Set(transactions.map(({ id }) => id))) {
    // One canonical URI may serve several transaction attachments.
    for (const { uri } of listTransactionAttachments(transactionId).reverse()) {
      requireActive(active);
      const existing = entries.get(uri);
      if (existing?.image.transactionIds.includes(transactionId)) continue;
      if (++linkCount > attachmentBackupLinkLimit) {
        throw new AttachmentBackupError('バックアップの上限は4,096件の取引との紐づけです。');
      }
      if (existing) {
        existing.image.transactionIds.push(transactionId);
        continue;
      }
      const file = new File(uri);
      if (file.size > transactionAttachmentMaxBytes) throw new AttachmentBackupError('添付画像が8 MBを超えています。');
      if (entries.size >= attachmentBackupImageLimit || total + file.size > attachmentBackupSizeLimit) {
        throw new AttachmentBackupError('バックアップの上限は1,024枚、合計128 MBです。');
      }
      const details = await inspectLocalImage(uri);
      total += details.bytes;
      entries.set(uri, { file, image: { ...details, transactionIds: [transactionId] } });
    }
  }
  if (!entries.size) throw new AttachmentBackupError('バックアップできる添付画像がありません。');
  const images = attachmentManifest(Array.from(entries.values(), ({ image }) => image), 2, transactionAttachmentMaxBytes, transactionAttachmentLimit);
  const { prefix, manifest } = encodeAttachmentManifest(images);
  const directory = newCacheDirectory('export');
  const file = new File(directory, `dmm-images-${Date.now()}.dmmimages`);
  let shared = false;
  try {
    file.create();
    const writer = file.open(FileMode.WriteOnly);
    try {
      const digest = sha256.create();
      for (const part of [prefix, manifest]) {
        digest.update(part);
        await writer.writeBytes(part);
      }
      for (const { file: source, image } of entries.values()) {
        requireActive(active);
        await readLocalImage(source, image, async (bytes) => {
          digest.update(bytes);
          await writer.writeBytes(bytes);
        });
      }
      await writer.writeBytes(digest.digest());
    } finally {
      writer.close();
    }
    requireActive(active);
    await share(file);
    shared = true;
    return linkCount;
  } finally {
    activeCache.delete(directory.uri);
    // Android may continue reading this URI after its share sheet returns.
    if (!shared) deleteCacheDirectory(directory);
  }
}

export async function stageAttachmentBackup(source: File, transactions: Transactions, active: () => boolean): Promise<StagedAttachmentBackup> {
  if (!transactionAttachmentsAvailable) throw new AttachmentBackupError('添付画像バックアップはAndroidで利用できます。');
  // Open the picker URI directly. Copying an arbitrary provider file would bypass the size limit.
  const reader = source.open(FileMode.ReadOnly);
  let directory: Directory | undefined;
  try {
    const prefix = await readExactly(reader, attachmentBackupPrefixBytes);
    const { length, version } = attachmentBackupHeader(prefix);
    const manifest = await readExactly(reader, length);
    const images = attachmentManifest(decodeAttachmentManifest(manifest), version, transactionAttachmentMaxBytes, transactionAttachmentLimit);
    requireActive(active);
    const ids = new Set(transactions.map(({ id }) => id));
    if (images.some((image) => image.transactionIds.some((id) => !ids.has(id)))) {
      throw new AttachmentBackupError('対応する取引が見つかりません。同じ家計データのJSONを先に復元してください。');
    }
    const archiveDigest = sha256.create().update(prefix).update(manifest);
    directory = newCacheDirectory('import');
    const staged: StagedImage[] = [];
    for (const [index, image] of images.entries()) {
      requireActive(active);
      const file = new File(directory, `${index}.${image.type === 'image/jpeg' ? 'jpg' : 'png'}`);
      file.create();
      const writer = file.open(FileMode.WriteOnly);
      const digest = sha256.create();
      try {
        await readImage(reader, image, async (bytes) => {
          archiveDigest.update(bytes);
          digest.update(bytes);
          await writer.writeBytes(bytes);
        });
      } finally {
        writer.close();
      }
      const imageDigest = bytesToHex(digest.digest());
      for (const transactionId of image.transactionIds) staged.push({ transactionId, file, digest: imageDigest });
    }
    const expected = await readExactly(reader, attachmentBackupDigestBytes);
    if (bytesToHex(archiveDigest.digest()) !== bytesToHex(expected) || (await reader.readBytes(1)).length) {
      throw new AttachmentBackupError('バックアップが破損しているか、内容が変更されています。');
    }
    requireActive(active);
    return { directory, images: staged };
  } catch (error) {
    if (directory) deleteCacheDirectory(directory);
    throw error;
  } finally {
    reader.close();
  }
}

export function discardAttachmentBackup(backup: StagedAttachmentBackup) {
  deleteCacheDirectory(backup.directory);
}

export async function restoreAttachmentBackup(backup: StagedAttachmentBackup, active: () => boolean) {
  const digests = new Map<string, Set<string>>();
  const counts = new Map<string, number>();
  const checkedFiles = new Set<File>();
  const planned: StagedImage[] = [];
  for (const image of backup.images) {
    requireActive(active);
    const id = image.transactionId;
    let existing = digests.get(id);
    if (!existing) {
      const attached = listTransactionAttachments(id);
      existing = new Set<string>();
      for (const item of attached) existing.add(await storedFileDigest(item.uri));
      digests.set(id, existing);
      counts.set(id, attached.length);
    }
    if (existing.has(image.digest)) continue;
    const count = (counts.get(id) ?? 0) + 1;
    if (count > transactionAttachmentLimit) {
      throw new AttachmentBackupError('上限を超える取引があります。復元前にその取引の添付画像を確認してください。');
    }
    if (!checkedFiles.has(image.file)) {
      if (await storedFileDigest(image.file.uri) !== image.digest) {
        throw new AttachmentBackupError('復元用の一時データが変更されました。ファイルを選び直してください。');
      }
      checkedFiles.add(image.file);
    }
    counts.set(id, count);
    existing.add(image.digest);
    planned.push(image);
  }

  const created: { id: string; name: string }[] = [];
  try {
    for (const image of planned) {
      requireActive(active);
      const attachment = await attachTransactionImage(image.transactionId, image.file.uri, active);
      if (!attachment) throw new AttachmentBackupError('画像を復元できませんでした。もう一度お試しください。');
      created.push({ id: image.transactionId, name: attachment.name });
      if (await storedFileDigest(attachment.uri) !== image.digest) {
        throw new AttachmentBackupError('復元した画像を照合できませんでした。');
      }
    }
    requireActive(active);
  } catch (error) {
    let cleaned = true;
    for (const { id, name } of created.reverse()) {
      try { removeTransactionAttachment(id, name); } catch { cleaned = false; }
    }
    if (!cleaned) throw new AttachmentBackupError('一部の画像が復元された可能性があります。同じバックアップを再試行できます。');
    throw error;
  }
  return { added: created.length, skipped: backup.images.length - created.length };
}
