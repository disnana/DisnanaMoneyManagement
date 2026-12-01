import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';
import { Directory, File, Paths } from 'expo-file-system';
import { readDirectoryAsync } from 'expo-file-system/legacy';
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
let linkGeneration = 0;
// Directory owners are learned from successful writes and matching real attachment directories.
const knownOwners = new Map<string, string>();
let attachmentSearch: AttachmentSearchIndex | undefined;
const searchListeners = new Set<() => void>();
let searchRefreshScheduled = false;
let committedTransactions: TransactionIDs | undefined;
let committedTransactionIds: ReadonlySet<string> | undefined;

const root = () => new Directory(Paths.document, 'transaction-images');
const contentsDirectory = () => new Directory(root(), 'content');
const directoryName = (id: string) => bytesToHex(sha256(utf8ToBytes(id)));
const directoryFor = (id: string) => new Directory(root(), directoryName(id));
const readyName = (name: string) => `${name}.ready`;

function files(directory: Directory) {
  return directory.exists ? directory.list().filter((entry): entry is File => entry instanceof File) : [];
}

function isTransactionDirectory(entry: Directory | File): entry is Directory {
  return entry instanceof Directory && transactionDirectoryName.test(entry.name);
}

function transactionDirectories() {
  const directory = root();
  return directory.exists ? directory.list().filter(isTransactionDirectory) : [];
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

function storedAttachments(directory: Directory): StoredAttachment[] {
  const entries = files(directory);
  const names = new Set(entries.map((entry) => entry.name));
  return entries.flatMap((entry): StoredAttachment[] => {
    if (attachmentName.test(entry.name) && names.has(readyName(entry.name))) {
      return [{ name: entry.name, uri: entry.uri }];
    }
    const link = readLink(entry.name);
    if (!link) return [];
    return [{ ...link, uri: contentFiles(link.content).image.uri }];
  });
}

function savedImages(directory: Directory): StoredAttachment[] {
  return storedAttachments(directory).filter(({ content }) => {
    if (!content) return true;
    const { image, ready } = contentFiles(content);
    return image.exists && ready.exists;
  });
}

/** Count committed links for restore even when their shared file needs repair. */
export function listTransactionAttachmentSlots(id: string) {
  return transactionAttachmentsAvailable ? storedAttachments(directoryFor(id)) : [];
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

export function subscribeTransactionAttachmentSearch(listener: () => void) {
  searchListeners.add(listener);
  return () => { searchListeners.delete(listener); };
}

function notifyAttachmentSearch() {
  if (!searchListeners.size || searchRefreshScheduled) return;
  searchRefreshScheduled = true;
  setTimeout(() => {
    searchRefreshScheduled = false;
    for (const listener of searchListeners) listener();
  }, 0);
}

export function invalidateAttachmentSearch() {
  attachmentSearch = undefined;
  notifyAttachmentSearch();
}

function recordSearchPresence(key: string, id: string | undefined, present: boolean) {
  if (present) linkGeneration += 1;
  if (present && id !== undefined) knownOwners.set(key, id);
  else knownOwners.delete(key);
  notifyAttachmentSearch();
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
  const digest = name.slice(0, 64);
  const matches = async () => image.exists && image.size === bytes.length && bytesToHex(sha256(await image.bytes())) === digest;
  if (ready.exists && await matches()) return;
  // Recover an interrupted write. Readers only follow links to ready images.
  contentsDirectory().create({ intermediates: true, idempotent: true });
  if (ready.exists) ready.delete();
  if (image.exists) image.delete();
  image.create();
  await image.write(bytes);
  if (!(await matches())) throw new Error('保存した画像を照合できませんでした。');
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

function releaseContent(name: string, held: PendingContent, linked: boolean) {
  if (--held.holders !== 0) return;
  pendingContents.delete(name);
  if (!linked) pruneUnusedContent(new Set([name]));
}

function deleteUnusedContent(unused: ReadonlySet<string>) {
  for (const name of unused) {
    if (pendingContents.has(name)) continue;
    const { image, ready } = contentFiles(name);
    if (ready.exists) ready.delete();
    if (image.exists) image.delete();
  }
}

async function pruneAfterConfirmingEmpty(unused: ReadonlySet<string>, ambiguous: readonly Directory[]) {
  const generation = linkGeneration;
  try {
    for (const directory of ambiguous) {
      // The legacy Android API rejects an unreadable directory instead of returning [].
      if ((await readDirectoryAsync(directory.uri)).length || generation !== linkGeneration) return;
    }
    deleteUnusedContent(unused);
  } catch {
    // Keep images whenever reference enumeration is inconclusive.
  }
}

function pruneUnusedContent(candidates?: ReadonlySet<string>) {
  try {
    const directory = contentsDirectory();
    if (!directory.exists || candidates?.size === 0) return;
    const names = candidates ?? new Set(files(directory).map((entry) => entry.name.replace(/\.ready$/, ''))
      .filter((name) => contentName.test(name)));
    const unused = new Set(names);
    if (!unused.size) return;

    const children = root().list();
    // The content directory was just observed, so an empty root listing is inconclusive.
    if (!children.length) return;
    const ambiguous: Directory[] = [];
    for (const transaction of children.filter(isTransactionDirectory)) {
      const entries = transaction.list();
      if (!entries.length) ambiguous.push(transaction);
      for (const entry of entries) {
        if (!(entry instanceof File)) continue;
        const link = readLink(entry.name);
        if (link) unused.delete(link.content);
      }
      if (!unused.size) return;
    }
    if (ambiguous.length) void pruneAfterConfirmingEmpty(unused, ambiguous);
    else deleteUnusedContent(unused);
  } catch {
    // A later load can retry orphan cleanup.
  }
}

function deleteDirectoryAfterRemovingChildren(directory: Directory, listedCount: number, removedCount: number) {
  // An empty modern Android listing can also mean I/O failure. Only remove a live folder
  // after all children from a nonempty listing were explicitly removed in this operation.
  if (listedCount > 0 && listedCount === removedCount && !pendingWrites.has(directory.name)) directory.delete();
}

export async function attachTransactionImage(id: string, uri: string, canAttach: () => boolean): Promise<TransactionAttachment | undefined> {
  return attachPreparedImage(id, () => readAttachmentImage(uri),
    () => Boolean(committedTransactions?.some((row) => row.id === id) && canAttach()));
}

async function attachPreparedImage(
  id: string,
  readImage: () => Promise<Awaited<ReturnType<typeof readAttachmentImage>>>,
  live: () => boolean,
  verifiedContent?: string,
): Promise<TransactionAttachment | undefined> {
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
    const image = await readImage();
    if (!active()) return;
    const { bytes, digest, extension } = image;
    content = image.content;
    const slots = storedAttachments(directory);
    const alreadyLinked = slots.some((entry) => entry.content === content);
    // Restore already inspected legacy copies before taking this shared body hold.
    if (!alreadyLinked && verifiedContent !== content && await containsAttachment(slots, image)) return;
    if (!active()) return;
    if (!alreadyLinked && slots.length >= transactionAttachmentLimit) {
      throw new Error(`添付できる画像は1件の取引につき${transactionAttachmentLimit}枚までです。`);
    }
    if (verifiedContent !== content) {
      held = holdContent(content, bytes);
      await held.ready;
    }
    if (!active()) return;
    if (alreadyLinked) {
      linked = storedAttachments(directory).some((entry) => entry.content === content);
      if (linked) invalidateAttachmentSearch();
      return;
    }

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
    if (held && content) releaseContent(content, held, linked);
  }
}

/** Freeze and verify one staged asset before publishing any of its transaction links. */
export async function restoreSharedTransactionImage(
  ids: readonly string[],
  uri: string,
  digest: string,
  canAttach: () => boolean,
  onLinked: (id: string, attachment: TransactionAttachment) => void,
  existingID?: string,
) {
  const transactions = committedTransactions;
  const active = () => committedTransactions === transactions && canAttach();
  if (!transactionAttachmentsAvailable || !transactions || !active()) {
    throw new Error('復元先の取引を確認できませんでした。');
  }
  const liveIds = committedTransactionIds ??= new Set(transactions.map(({ id }) => id));
  if ((existingID !== undefined && !liveIds.has(existingID)) || ids.some((id) => !liveIds.has(id))) {
    throw new Error('復元先の取引を確認できませんでした。');
  }

  const image = await readAttachmentImage(uri);
  if (image.digest !== digest || !active()) throw new Error('復元する画像か取引が変更されました。');

  const held = holdContent(image.content, image.bytes);
  let linked = false;
  try {
    await held.ready;
    if (existingID !== undefined) {
      linked = storedAttachments(directoryFor(existingID)).some(({ content }) => content === image.content);
      if (!linked) throw new Error('復元先の添付が変更されました。もう一度お試しください。');
    }
    for (const id of ids) {
      const attachment = await attachPreparedImage(id, async () => image, active, image.content);
      if (!attachment) throw new Error('画像を復元できませんでした。もう一度お試しください。');
      linked = true;
      onLinked(id, attachment);
    }
    if (!active()) throw new Error('復元先の取引が変更されました。');
  } finally {
    releaseContent(image.content, held, linked);
  }
}

function removeStoredAttachment(id: string, name: string, removedContent: Set<string>) {
  if (!transactionAttachmentsAvailable || !attachmentName.test(name)) return;
  const directory = directoryFor(id);
  try {
    const entries = directory.exists ? directory.list() : [];
    let removedCount = 0;
    for (const entry of entries) {
      if (!(entry instanceof File)) continue;
      const link = readLink(entry.name);
      if (link?.name === name) {
        entry.delete();
        removedCount += 1;
        removedContent.add(link.content);
      } else if (entry.name === name || entry.name === readyName(name)) {
        entry.delete();
        removedCount += 1;
      }
    }
    deleteDirectoryAfterRemovingChildren(directory, entries.length, removedCount);
    if (removedCount > 0 && (attachmentSearch || knownOwners.has(directory.name))) {
      try {
        recordSearchPresence(directory.name, id, savedImages(directory).length > 0);
      } catch {
        // The deletion succeeded. Rebuild the search on its next use instead of reporting a failed deletion.
        invalidateAttachmentSearch();
      }
    }
  } catch (error) {
    invalidateAttachmentSearch();
    throw error;
  }
}

export function removeTransactionAttachment(id: string, name: string) {
  const removedContent = new Set<string>();
  try {
    removeStoredAttachment(id, name, removedContent);
  } finally {
    pruneUnusedContent(removedContent);
  }
}

export function rollbackTransactionAttachments(attachments: readonly { id: string; name: string }[]) {
  const removedContent = new Set<string>();
  let complete = true;
  for (let index = attachments.length - 1; index >= 0; index--) {
    const { id, name } = attachments[index];
    try { removeStoredAttachment(id, name, removedContent); }
    catch { complete = false; }
  }
  pruneUnusedContent(removedContent);
  return complete;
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
    invalidateAttachmentSearch();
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
            const entries = directory.list();
            const names = new Set(entries.map((entry) => entry.name));
            let removedCount = 0;
            for (const entry of entries) {
              if (!(entry instanceof File)) continue;
              const image = entry.name.endsWith('.ready') ? entry.name.slice(0, -6) : undefined;
              const partialImage = attachmentName.test(entry.name) && !names.has(readyName(entry.name));
              const partialMarker = image && attachmentName.test(image) && !names.has(image);
              if (!partialImage && !partialMarker) continue;
              entry.delete();
              removedCount += 1;
            }
            deleteDirectoryAfterRemovingChildren(directory, entries.length, removedCount);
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
  if (startup || previous !== transactions) committedTransactionIds = undefined;
  if (startup) {
    invalidateAttachmentSearch();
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
