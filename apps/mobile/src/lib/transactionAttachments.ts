import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';
import { Directory, File, Paths } from 'expo-file-system';
import { Platform } from 'react-native';
import { localImageMimeType } from './localImageFiles';

export const transactionAttachmentsAvailable = Platform.OS === 'android';
export const transactionAttachmentLimit = 4;
export const transactionAttachmentMaxBytes = 8 * 1024 * 1024;

export type TransactionAttachment = { name: string; uri: string };
type StoredAttachment = TransactionAttachment & { content?: string };
type PendingContent = { holders: number; ready: Promise<void> };
type TransactionIDs = readonly { id: string }[];
type AttachmentSearchIndex = {
  attached: Set<string>;
  unidentified: Set<string>;
  last?: { transactions: TransactionIDs; matches: Set<string> };
};

const attachmentName = /^[a-z0-9]+-[a-z0-9]{10}\.(jpg|png)$/;
const transactionDirectoryName = /^[a-f0-9]{64}$/;
const contentName = /^[a-f0-9]{64}\.(jpg|png)$/;
const linkName = /^([a-z0-9]+-[a-z0-9]{10}\.(jpg|png))\.([a-f0-9]{64})\.ref$/;
const pendingWrites = new Map<string, { cancelled: boolean }>();
const pendingContents = new Map<string, PendingContent>();
// Directory owners are learned from successful writes and matching real attachment directories.
const knownOwners = new Map<string, string>();
let attachmentSearch: AttachmentSearchIndex | undefined;
let committedTransactions: TransactionIDs | undefined;

const root = () => new Directory(Paths.document, 'transaction-images');
const contentsDirectory = () => new Directory(root(), 'content');
const directoryName = (id: string) => bytesToHex(sha256(utf8ToBytes(id)));
const directoryFor = (id: string) => new Directory(root(), directoryName(id));
const readyName = (name: string) => `${name}.ready`;

function files(directory: Directory) {
  return directory.exists ? directory.list().filter((entry): entry is File => entry instanceof File) : [];
}

function transactionDirectories() {
  const directory = root();
  return directory.exists ? directory.list().filter((entry): entry is Directory =>
    entry instanceof Directory && transactionDirectoryName.test(entry.name)) : [];
}

function readLink(name: string) {
  const match = linkName.exec(name);
  if (!match) return undefined;
  return { name: match[1], content: `${match[3]}.${match[2]}` };
}

function contentFiles(name: string) {
  const directory = contentsDirectory();
  return { image: new File(directory, name), ready: new File(directory, readyName(name)) };
}

function savedImages(directory: Directory): StoredAttachment[] {
  const entries = files(directory);
  const names = new Set(entries.map((entry) => entry.name));
  return entries.flatMap((entry): StoredAttachment[] => {
    if (attachmentName.test(entry.name) && names.has(readyName(entry.name))) {
      return [{ name: entry.name, uri: entry.uri }];
    }
    const link = readLink(entry.name);
    if (!link) return [];
    const { image, ready } = contentFiles(link.content);
    if (!image.exists || !ready.exists) return [];
    return [{ ...link, uri: image.uri }];
  });
}

export function listTransactionAttachments(id: string): TransactionAttachment[] {
  if (!transactionAttachmentsAvailable) return [];
  return savedImages(directoryFor(id)).map(({ name, uri }) => ({ name, uri }))
    .sort((left, right) => right.name.localeCompare(left.name));
}

function buildAttachmentSearch(): AttachmentSearchIndex {
  const index: AttachmentSearchIndex = { attached: new Set(), unidentified: new Set() };
  const directories = transactionDirectories();
  if (!directories.length) return index;
  const names = new Set(files(contentsDirectory()).map((entry) => entry.name));
  const readyContents = new Set([...names].filter((name) => contentName.test(name) && names.has(readyName(name))));
  for (const directory of directories) {
    const children = new Set(files(directory).map((entry) => entry.name));
    const hasImage = [...children].some((name) => {
      if (attachmentName.test(name)) return children.has(readyName(name));
      const link = readLink(name);
      return link !== undefined && readyContents.has(link.content);
    });
    if (!hasImage) continue;
    const owner = knownOwners.get(directory.name);
    if (owner !== undefined) index.attached.add(owner);
    else index.unidentified.add(directory.name);
  }
  return index;
}

export function listTransactionsWithAttachments(transactions: TransactionIDs): Set<string> {
  if (!transactionAttachmentsAvailable || !transactions.length) return new Set();
  const index = attachmentSearch ??= buildAttachmentSearch();
  if (index.last?.transactions === transactions) return new Set(index.last.matches);
  const matches = new Set<string>();
  for (const { id } of transactions) {
    if (index.attached.has(id)) {
      matches.add(id);
    } else if (index.unidentified.size) {
      const key = directoryName(id);
      if (index.unidentified.delete(key)) {
        knownOwners.set(key, id);
        index.attached.add(id);
        matches.add(id);
      }
    }
  }
  index.last = { transactions, matches };
  return new Set(matches);
}

function recordSearchPresence(key: string, id: string | undefined, present: boolean) {
  if (present && id !== undefined) knownOwners.set(key, id);
  else knownOwners.delete(key);
  const index = attachmentSearch;
  if (!index) return;
  index.unidentified.delete(key);
  if (id !== undefined) {
    if (present) index.attached.add(id);
    else index.attached.delete(id);
  }
  index.last = undefined;
}

async function readAttachmentImage(uri: string) {
  const source = new File(uri);
  const size = source.size;
  if (!source.exists || size < 8) throw new Error('画像を読み込めませんでした。');
  if (size > transactionAttachmentMaxBytes) throw new Error('8 MB以下の画像を選んでください。');
  const bytes = await source.bytes();
  if (bytes.length > transactionAttachmentMaxBytes) throw new Error('8 MB以下の画像を選んでください。');
  const type = localImageMimeType(bytes);
  if (bytes.length < 8 || !type) throw new Error('JPEGまたはPNGの画像を選んでください。');
  const extension = type === 'image/jpeg' ? 'jpg' : 'png';
  const digest = bytesToHex(sha256(bytes));
  return { bytes, digest, extension, content: `${digest}.${extension}` };
}

async function containsAttachment(attachments: readonly StoredAttachment[], image: Awaited<ReturnType<typeof readAttachmentImage>>) {
  if (attachments.some((entry) => entry.content === image.content)) return true;
  for (const attachment of attachments) {
    if (attachment.content) continue;
    const legacy = new File(attachment.uri);
    if (legacy.size !== image.bytes.length) continue;
    const bytes = await legacy.bytes();
    if (bytesToHex(sha256(bytes)) === image.digest) return true;
  }
  return false;
}

export async function hasTransactionAttachmentContent(id: string, uri: string): Promise<boolean> {
  if (!transactionAttachmentsAvailable) return false;
  const image = await readAttachmentImage(uri);
  return containsAttachment(savedImages(directoryFor(id)), image);
}

async function writeContent(name: string, bytes: Uint8Array) {
  const { image, ready } = contentFiles(name);
  if (image.exists && ready.exists) {
    if (image.size !== bytes.length) throw new Error('保存済みの画像を確認できませんでした。');
    return;
  }
  // Recover an interrupted write. Readers only follow links to ready images.
  contentsDirectory().create({ intermediates: true, idempotent: true });
  if (ready.exists) ready.delete();
  if (image.exists) image.delete();
  image.create();
  await image.write(bytes);
  if (!image.exists || image.size !== bytes.length) throw new Error('画像を保存できませんでした。');
  ready.create();
}

function holdContent(name: string, bytes: Uint8Array): PendingContent {
  let pending = pendingContents.get(name);
  if (!pending) {
    pending = { holders: 0, ready: Promise.resolve().then(() => writeContent(name, bytes)) };
    pendingContents.set(name, pending);
  }
  pending.holders += 1;
  return pending;
}

function pruneUnusedContent(candidates?: ReadonlySet<string>) {
  try {
    const directory = contentsDirectory();
    if (!directory.exists || candidates?.size === 0) return;
    const names = candidates ?? new Set(files(directory).map((entry) => entry.name.replace(/\.ready$/, ''))
      .filter((name) => contentName.test(name)));
    const unused = new Set(names);
    if (!unused.size) return;

    // Stop before deleting anything if a transaction directory cannot be read.
    for (const transaction of transactionDirectories()) {
      for (const entry of files(transaction)) {
        const link = readLink(entry.name);
        if (link) unused.delete(link.content);
      }
      if (!unused.size) return;
    }
    for (const name of unused) {
      if (pendingContents.has(name)) continue;
      const { image, ready } = contentFiles(name);
      if (ready.exists) ready.delete();
      if (image.exists) image.delete();
    }
  } catch {
    // A later load can retry orphan cleanup.
  }
}

export async function attachTransactionImage(id: string, uri: string, canAttach: () => boolean): Promise<TransactionAttachment | undefined> {
  const live = () => committedTransactions?.some((row) => row.id === id) && canAttach();
  if (!transactionAttachmentsAvailable || !live()) return;
  const directory = directoryFor(id);
  const key = directory.name;
  if (pendingWrites.has(key)) return;

  const operation = { cancelled: false };
  pendingWrites.set(key, operation);
  const active = () => !operation.cancelled && live();
  let held: PendingContent | undefined;
  let content: string | undefined;
  let linked = false;
  try {
    const image = await readAttachmentImage(uri);
    if (!active()) return;
    const { bytes, digest, extension } = image;
    content = image.content;
    const saved = savedImages(directory);
    if (await containsAttachment(saved, image) || !active()) return;
    if (saved.length >= transactionAttachmentLimit) {
      throw new Error(`添付できる画像は1件の取引につき${transactionAttachmentLimit}枚までです。`);
    }
    held = holdContent(content, bytes);
    await held.ready;
    if (!active()) return;

    directory.create({ intermediates: true, idempotent: true });
    const nonce = Math.random().toString(36).slice(2, 12).padEnd(10, '0');
    const name = `${Date.now().toString(36)}-${nonce}.${extension}`;
    if (files(directory).some((entry) => entry.name === name || readLink(entry.name)?.name === name)) {
      throw new Error('画像を保存できませんでした。');
    }
    // A complete shared image is linked by publishing an empty file with a validated name.
    new File(directory, `${name}.${digest}.ref`).create();
    linked = true;
    recordSearchPresence(key, id, true);
    return { name, uri: contentFiles(content).image.uri };
  } finally {
    pendingWrites.delete(key);
    if (held && content && --held.holders === 0) {
      pendingContents.delete(content);
      if (!linked) pruneUnusedContent(new Set([content]));
    }
  }
}

export function removeTransactionAttachment(id: string, name: string) {
  if (!transactionAttachmentsAvailable || !attachmentName.test(name)) return;
  const directory = directoryFor(id);
  const removedContent = new Set<string>();
  try {
    for (const entry of files(directory)) {
      const link = readLink(entry.name);
      if (link?.name === name) {
        entry.delete();
        removedContent.add(link.content);
      } else if (entry.name === name || entry.name === readyName(name)) {
        entry.delete();
      }
    }
    if (directory.exists && !pendingWrites.has(directory.name) && directory.list().length === 0) directory.delete();
    if (attachmentSearch || knownOwners.has(directory.name)) {
      try {
        recordSearchPresence(directory.name, id, savedImages(directory).length > 0);
      } catch {
        // The deletion succeeded. Rebuild the search on its next use instead of reporting a failed deletion.
        attachmentSearch = undefined;
      }
    }
  } catch (error) {
    attachmentSearch = undefined;
    throw error;
  } finally {
    pruneUnusedContent(removedContent);
  }
}

function deleteTransactionAttachments(directory: Directory, removedContent: Set<string>) {
  const operation = pendingWrites.get(directory.name);
  if (operation) operation.cancelled = true;
  try {
    for (const entry of files(directory)) {
      const link = readLink(entry.name);
      if (link) removedContent.add(link.content);
    }
    if (directory.exists) directory.delete();
    recordSearchPresence(directory.name, knownOwners.get(directory.name), false);
  } catch {
    attachmentSearch = undefined;
    // The transaction is already gone. Retry file cleanup on a later load.
  }
}

function matchLiveDirectories(directories: readonly Directory[], transactions: TransactionIDs) {
  const unidentified = new Set(directories.map((directory) => directory.name));
  const retained = new Set<string>();
  const knownDirectoryFor = new Map([...knownOwners].map(([key, id]) => [id, key]));
  if (knownDirectoryFor.size) {
    for (const { id } of transactions) {
      const key = knownDirectoryFor.get(id);
      if (key !== undefined && unidentified.delete(key)) retained.add(key);
      if (!unidentified.size) break;
    }
  }
  if (unidentified.size) {
    for (const { id } of transactions) {
      if (knownDirectoryFor.has(id)) continue;
      const key = directoryName(id);
      if (unidentified.delete(key)) {
        knownOwners.set(key, id);
        retained.add(key);
      }
      if (!unidentified.size) break;
    }
  }
  return retained;
}

function pruneTransactionAttachments(transactions: TransactionIDs, removePartialCopies: boolean) {
  const removedContent = new Set<string>();
  try {
    const directories = transactionDirectories();
    if (directories.length) {
      const retained = matchLiveDirectories(directories, transactions);
      for (const directory of directories) {
        if (!retained.has(directory.name)) {
          deleteTransactionAttachments(directory, removedContent);
        } else if (removePartialCopies && !pendingWrites.has(directory.name)) {
          try {
            const entries = files(directory);
            const names = new Set(entries.map((entry) => entry.name));
            for (const entry of entries) {
              if (attachmentName.test(entry.name) && !names.has(readyName(entry.name))) entry.delete();
              if (entry.name.endsWith('.ready')) {
                const image = entry.name.slice(0, -6);
                if (attachmentName.test(image) && !names.has(image)) entry.delete();
              }
            }
            if (directory.list().length === 0) directory.delete();
          } catch {
            // One unreadable directory must not prevent cleanup of the remaining ones.
          }
        }
      }
    }
  } catch {
    // Attachment cleanup must not block loading or saving the finance database.
  }
  pruneUnusedContent(removePartialCopies ? undefined : removedContent);
}

// Call only after the finance database has committed the new state.
export function reconcileTransactionAttachments(transactions: TransactionIDs, { updatedId, startup = false }: {
  updatedId?: string;
  startup?: boolean;
} = {}) {
  if (!transactionAttachmentsAvailable) return;
  const previous = committedTransactions;
  committedTransactions = transactions;
  if (startup) {
    attachmentSearch = undefined;
    knownOwners.clear();
  } else if (attachmentSearch) {
    attachmentSearch.last = undefined;
  }
  if (updatedId !== undefined) {
    if (!transactions.some((row) => row.id === updatedId)) {
      const removedContent = new Set<string>();
      deleteTransactionAttachments(directoryFor(updatedId), removedContent);
      pruneUnusedContent(removedContent);
    }
  } else if (startup || previous !== transactions) {
    // There may be a pending attachment before its directory has been created.
    if (pendingWrites.size) {
      const retained = new Set(transactions.map(({ id }) => directoryName(id)));
      for (const [key, operation] of pendingWrites) {
        if (!retained.has(key)) operation.cancelled = true;
      }
    }
    pruneTransactionAttachments(transactions, startup);
  }
}
