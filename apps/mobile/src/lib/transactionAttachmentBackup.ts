import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { Directory, File, FileMode, Paths, type FileHandle } from 'expo-file-system';
import {
  AttachmentBackupError, attachmentBackupDigestBytes, attachmentBackupHeader, attachmentBackupImageLimit,
  attachmentBackupLinkLimit, attachmentBackupManifestLimit, attachmentBackupPrefixBytes, attachmentBackupSizeLimit,
  attachmentManifest, decodeAttachmentManifest, encodeAttachmentJson, encodeAttachmentManifest,
  type ArchivedAsset, type ArchivedImage,
} from './attachmentBackupFormat';
import { inspectLocalImage, localImageMimeType } from './localImageFiles';
import {
  invalidateAttachmentSearch, listTransactionAttachments, listTransactionAttachmentSlots, listTransactionsWithAttachments,
  restoreSharedTransactionImage, rollbackTransactionAttachments,
  transactionAttachmentLimit, transactionAttachmentMaxBytes, transactionAttachmentsAvailable,
} from './transactionAttachments';

type StagedImage = { transactionId: string; file: File; digest: string };
type Transactions = readonly { id: string }[];
export type StagedAttachmentBackup = { directory: Directory; images: readonly StagedImage[] };
type BackupEntry = { file: File; image: ArchivedAsset };
type BackupPart = { entries: BackupEntry[]; bytes: number; metadataBytes: number; links: number };
export type AttachmentBackupExport = { createdAt: number; parts: readonly BackupPart[] };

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

export async function prepareAttachmentBackup(transactions: Transactions, active: () => boolean): Promise<AttachmentBackupExport> {
  if (!transactionAttachmentsAvailable) throw new AttachmentBackupError('添付画像バックアップはAndroidで利用できます。');
  const attachments = new Map<string, { file: File; details: ArchivedImage; ids: Set<string> }>();
  for (const transactionId of listTransactionsWithAttachments(transactions)) {
    if (!transactionId.length || transactionId.length > 1024) {
      throw new AttachmentBackupError('バックアップ内の取引IDが正しくありません。');
    }
    for (const { uri } of listTransactionAttachments(transactionId).reverse()) {
      requireActive(active);
      const existing = attachments.get(uri);
      if (existing) {
        existing.ids.add(transactionId);
      } else {
        const file = new File(uri);
        if (file.size > transactionAttachmentMaxBytes) throw new AttachmentBackupError('添付画像が8 MBを超えています。');
        const details = await inspectLocalImage(uri);
        if (details.bytes > transactionAttachmentMaxBytes) throw new AttachmentBackupError('添付画像が8 MBを超えています。');
        attachments.set(uri, { file, details, ids: new Set([transactionId]) });
      }
    }
  }
  if (!attachments.size) throw new AttachmentBackupError('バックアップできる添付画像がありません。');

  const parts: BackupPart[] = [];
  let part: BackupPart = { entries: [], bytes: 0, metadataBytes: 2, links: 0 };
  for (const { file, details, ids } of attachments.values()) {
    const assetMetadataBytes = encodeAttachmentJson({ ...details, transactionIds: [] }).length;
    let current: BackupEntry | undefined;
    for (const id of ids) {
      const idBytes = encodeAttachmentJson(id).length;
      const metadataBytes = idBytes + (current ? 1 : assetMetadataBytes + Number(part.entries.length > 0));
      if (part.links === attachmentBackupLinkLimit || part.metadataBytes + metadataBytes > attachmentBackupManifestLimit ||
          (!current && (part.entries.length === attachmentBackupImageLimit || part.bytes + details.bytes > attachmentBackupSizeLimit))) {
        parts.push(part);
        part = { entries: [], bytes: 0, metadataBytes: 2, links: 0 };
        current = undefined;
      }
      if (!current) {
        if (part.entries.length) part.metadataBytes += 1;
        current = { file, image: { ...details, transactionIds: [] } };
        part.entries.push(current);
        part.bytes += details.bytes;
        part.metadataBytes += assetMetadataBytes;
      }
      part.metadataBytes += idBytes + Number(current.image.transactionIds.length > 0);
      current.image.transactionIds.push(id);
      part.links += 1;
    }
  }
  parts.push(part);
  requireActive(active);
  return { createdAt: Date.now(), parts };
}

export async function exportAttachmentBackupPart(
  backup: AttachmentBackupExport, index: number, active: () => boolean, share: (file: File) => Promise<void>,
) {
  requireActive(active);
  const part = backup.parts[index];
  if (!part) throw new AttachmentBackupError('指定されたバックアップを開けません。');
  const images = attachmentManifest(part.entries.map(({ image }) => image), 2, transactionAttachmentMaxBytes, transactionAttachmentLimit);
  const { prefix, manifest } = encodeAttachmentManifest(images);
  const directory = newCacheDirectory('export');
  const total = backup.parts.length;
  const partSuffix = total > 1 ? `-${String(index + 1).padStart(String(total).length, '0')}-of-${total}` : '';
  const file = new File(directory, `dmm-images-${backup.createdAt}${partSuffix}.dmmimages`);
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
      for (const { file: source, image } of part.entries) {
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
    return part.links;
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
  const inventory = new Map<string, { shared: Set<string>; pending: Set<string>; legacyDigests: Set<string>; count: number }>();
  const existingAssetDigests = new Map<string, string>();
  const checkedFiles = new Set<File>();
  const planned = new Map<string, { file: File; ids: string[]; existingID?: string }>();
  for (const image of backup.images) {
    requireActive(active);
    const id = image.transactionId;
    let existing = inventory.get(id);
    if (!existing) {
      const slots = listTransactionAttachmentSlots(id);
      existing = { shared: new Set(), pending: new Set(), legacyDigests: new Set(), count: slots.length };
      for (const { uri, content } of slots) {
        if (content) {
          // The reference owns this slot, even if its target bytes are missing or damaged.
          existing.shared.add(content);
          continue;
        }
        let digest = existingAssetDigests.get(uri);
        if (digest === undefined) {
          digest = await storedFileDigest(uri);
          existingAssetDigests.set(uri, digest);
        }
        existing.legacyDigests.add(digest);
      }
      inventory.set(id, existing);
    }
    const content = `${image.digest}.${image.file.name.endsWith('.png') ? 'png' : 'jpg'}`;
    if (existing.pending.has(content)) continue;
    const alreadyLinked = existing.shared.has(content);
    if (!alreadyLinked && existing.legacyDigests.has(image.digest)) continue;
    if (!alreadyLinked && existing.count >= transactionAttachmentLimit) {
      throw new AttachmentBackupError('上限を超える取引があります。復元前にその取引の添付画像を確認してください。');
    }
    if (!checkedFiles.has(image.file)) {
      if (await storedFileDigest(image.file.uri) !== image.digest) {
        throw new AttachmentBackupError('復元用の一時データが変更されました。ファイルを選び直してください。');
      }
      checkedFiles.add(image.file);
    }
    let asset = planned.get(image.digest);
    if (!asset) {
      asset = { file: image.file, ids: [] };
      planned.set(image.digest, asset);
    }
    if (!alreadyLinked) {
      existing.count++;
      existing.pending.add(content);
      asset.ids.push(id);
    } else if (asset.existingID === undefined) {
      asset.existingID = id;
    }
  }

  const created: { id: string; name: string }[] = [];
  try {
    for (const [digest, { file, ids, existingID }] of planned) {
      requireActive(active);
      await restoreSharedTransactionImage(ids, file.uri, digest, active, (id, attachment) => {
        created.push({ id, name: attachment.name });
      }, existingID);
    }
    requireActive(active);
  } catch (error) {
    if (!rollbackTransactionAttachments(created)) throw new AttachmentBackupError('一部の画像が復元された可能性があります。同じバックアップを再試行できます。');
    throw error;
  } finally {
    // A repaired shared body can reveal an existing link outside this archive.
    if (planned.size) invalidateAttachmentSearch();
  }
  return { added: created.length, skipped: backup.images.length - created.length };
}
