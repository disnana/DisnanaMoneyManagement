import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';
import { Directory, File, Paths } from 'expo-file-system';
import type { ReceiptJobInput } from './androidReceiptClient';
import type { ReceiptGroup } from './receiptDraftFiles';

const jobID = /^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/;
const pageID = /^g[1-9][0-9]*-p[1-9][0-9]*$/;

const accountDirectory = (account: string) =>
  new Directory(Paths.document, 'receipt-image-copies', bytesToHex(sha256(utf8ToBytes(account))));
const copiesDirectory = (account: string, job: string) => new Directory(accountDirectory(account), job);

export function receiptImageImportKey(account: string, job: string, group: string, documentIndex: number) {
  return bytesToHex(sha256(utf8ToBytes(JSON.stringify([account, job, group, documentIndex]))));
}

export async function saveReceiptImageCopies(
  account: string,
  job: string,
  input: ReceiptJobInput,
  groups: readonly ReceiptGroup[],
  canSave: () => boolean,
) {
  if (!jobID.test(job) || !canSave()) throw new Error('画像の控えを保存できませんでした。');
  const directory = copiesDirectory(account, job);
  if (directory.exists) throw new Error('この受付の画像がすでに保存されています。');
  try {
    directory.create({ intermediates: true });
    for (const [groupIndex, group] of input.request.groups.entries()) {
      for (const [pageIndex, image] of group.images.entries()) {
        const page = groups[groupIndex]?.id === group.id ? groups[groupIndex].pages[pageIndex] : undefined;
        if (!canSave() || !page || !pageID.test(image.id) || image.mime_type !== page.type) {
          throw new Error('画像の控えを保存できませんでした。');
        }
        const destination = new File(directory, `${image.id}.${page.type === 'image/jpeg' ? 'jpg' : 'png'}`);
        await new File(page.uri).copy(destination);
        if (!destination.exists || destination.size !== page.bytes) throw new Error('画像の控えを保存できませんでした。');
      }
    }
    if (!canSave()) throw new Error('画像の控えを保存できませんでした。');
    new File(directory, '.ready').create();
  } catch {
    removeReceiptImageCopies(account, job);
    throw new Error('画像の控えを保存できませんでした。空き容量を確認するか、画像を残さず送信してください。');
  }
}

export function listReceiptImageCopies(account: string, job: string, ids: readonly string[]) {
  if (!jobID.test(job)) return [];
  try {
    const directory = copiesDirectory(account, job);
    if (!new File(directory, '.ready').exists) return [];
    return [...new Set(ids)].flatMap((id) => {
      if (!pageID.test(id)) return [];
      const jpeg = new File(directory, `${id}.jpg`);
      const image = jpeg.exists ? jpeg : new File(directory, `${id}.png`);
      return image.exists ? [{ id, uri: image.uri }] : [];
    });
  } catch {
    return [];
  }
}

export function removeReceiptImageCopies(account: string, job: string) {
  if (!jobID.test(job)) return;
  try {
    const directory = copiesDirectory(account, job);
    if (directory.exists) directory.delete();
  } catch {
    // A later archive visit can retry cleanup.
  }
}

export function pruneReceiptImageCopies(account: string, keptJobs: ReadonlySet<string>) {
  try {
    const directory = accountDirectory(account);
    if (!directory.exists) return;
    for (const entry of directory.list()) {
      if (!(entry instanceof Directory) || !jobID.test(entry.name)) continue;
      if (!keptJobs.has(entry.name) || !new File(entry, '.ready').exists) removeReceiptImageCopies(account, entry.name);
    }
  } catch {
    // A read failure must not prevent the user from reading the archive.
  }
}
