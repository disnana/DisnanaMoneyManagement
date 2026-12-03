import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';
import { Directory, File, Paths } from 'expo-file-system';
import { Platform } from 'react-native';
import { inspectLocalImage } from './localImageFiles';

export const transactionAttachmentsAvailable = Platform.OS === 'android' || Platform.OS === 'ios';
export const transactionAttachmentLimit = 4;
export const transactionAttachmentMaxBytes = 8 * 1024 * 1024;

export type TransactionAttachment = { name: string; uri: string };

const attachmentName = /^[a-z0-9]+-[a-z0-9]{10}\.(jpg|png)$/;
const transactionDirectoryName = /^[a-f0-9]{64}$/;
const pendingWrites = new Set<string>();
let committedTransactions: readonly { id: string }[] | undefined;

const root = () => new Directory(Paths.document, 'transaction-images');
const directoryName = (id: string) => bytesToHex(sha256(utf8ToBytes(id)));
const directoryFor = (id: string) => new Directory(root(), directoryName(id));
const readyName = (name: string) => `${name}.ready`;

function savedImages(directory: Directory): File[] {
  if (!directory.exists) return [];
  const files = directory.list().filter((entry): entry is File => entry instanceof File);
  const names = new Set(files.map((file) => file.name));
  return files.filter((file) => attachmentName.test(file.name) && names.has(readyName(file.name)));
}

export function listTransactionAttachments(id: string): TransactionAttachment[] {
  if (!transactionAttachmentsAvailable) return [];
  return savedImages(directoryFor(id)).map(({ name, uri }) => ({ name, uri }))
    .sort((left, right) => right.name.localeCompare(left.name));
}

export async function attachTransactionImage(id: string, uri: string, canAttach: () => boolean): Promise<boolean> {
  const active = () => committedTransactions?.some((row) => row.id === id) && canAttach();
  if (!transactionAttachmentsAvailable || !active()) return false;
  const directory = directoryFor(id);
  const key = directory.name;
  if (pendingWrites.has(key)) return false;
  pendingWrites.add(key);
  let incomplete: File | undefined;
  try {
    if (savedImages(directory).length >= transactionAttachmentLimit) {
      throw new Error(`添付できる画像は1件の取引につき${transactionAttachmentLimit}枚までです。`);
    }
    const source = new File(uri);
    if (source.size > transactionAttachmentMaxBytes) throw new Error('8 MB以下の画像を選んでください。');
    const { type, bytes } = await inspectLocalImage(uri);
    if (bytes > transactionAttachmentMaxBytes) throw new Error('8 MB以下の画像を選んでください。');
    if (!active()) return false;

    directory.create({ intermediates: true, idempotent: true });
    const nonce = Math.random().toString(36).slice(2, 12).padEnd(10, '0');
    const name = `${Date.now().toString(36)}-${nonce}.${type === 'image/jpeg' ? 'jpg' : 'png'}`;
    const destination = new File(directory, name);
    const marker = new File(directory, readyName(name));
    if (destination.exists || marker.exists) throw new Error('画像を保存できませんでした。');
    incomplete = destination;
    await source.copy(incomplete);
    if (!active()) return false;
    if (!incomplete.exists || incomplete.size !== bytes) throw new Error('画像を保存できませんでした。');
    // The marker publishes the image only after the copy finishes, including on Android releases without atomic rename.
    marker.create();
    incomplete = undefined;
    return true;
  } finally {
    try {
      if (incomplete?.exists) incomplete.delete();
    } catch {
      // The next load removes a partial copy if the process could not remove it.
    } finally {
      pendingWrites.delete(key);
    }
  }
}

export function removeTransactionAttachment(id: string, name: string) {
  if (!transactionAttachmentsAvailable || !attachmentName.test(name)) return;
  const directory = directoryFor(id);
  const file = new File(directory, name);
  if (file.exists) file.delete();
  const marker = new File(directory, readyName(name));
  if (marker.exists) marker.delete();
  if (directory.exists && !pendingWrites.has(directory.name) && directory.list().length === 0) directory.delete();
}

function deleteTransactionAttachments(id: string) {
  try {
    const directory = directoryFor(id);
    if (directory.exists) directory.delete();
  } catch {
    // The transaction is already gone. Retry file cleanup on a later load.
  }
}

function pruneTransactionAttachments(transactions: readonly { id: string }[], removePartialCopies: boolean) {
  try {
    const directory = root();
    if (!directory.exists) return;
    const entries = directory.list().filter(
      (entry): entry is Directory => entry instanceof Directory && transactionDirectoryName.test(entry.name),
    );
    if (!entries.length) return;
    const missing = new Set(entries.map((entry) => entry.name));
    for (const { id } of transactions) {
      missing.delete(directoryName(id));
      if (!missing.size) break;
    }
    for (const entry of entries) {
      try {
        if (missing.has(entry.name)) {
          entry.delete();
        } else if (removePartialCopies && !pendingWrites.has(entry.name)) {
          const files = entry.list().filter((file): file is File => file instanceof File);
          const names = new Set(files.map((file) => file.name));
          for (const file of files) {
            if (attachmentName.test(file.name) && !names.has(readyName(file.name))) file.delete();
            if (file.name.endsWith('.ready')) {
              const image = file.name.slice(0, -6);
              if (attachmentName.test(image) && !names.has(image)) file.delete();
            }
          }
          if (entry.list().length === 0) entry.delete();
        }
      } catch {
        // One unreadable directory must not prevent cleanup of the remaining ones.
      }
    }
  } catch {
    // Attachment cleanup must not block loading or saving the finance database.
  }
}

// Call only after the finance database has committed the new state.
export function reconcileTransactionAttachments(transactions: readonly { id: string }[], { updatedId, startup = false }: {
  updatedId?: string;
  startup?: boolean;
} = {}) {
  if (!transactionAttachmentsAvailable) return;
  const previous = committedTransactions;
  committedTransactions = transactions;
  if (updatedId !== undefined) {
    if (!transactions.some((row) => row.id === updatedId)) deleteTransactionAttachments(updatedId);
  } else if (startup || previous !== transactions) {
    pruneTransactionAttachments(transactions, startup);
  }
}
