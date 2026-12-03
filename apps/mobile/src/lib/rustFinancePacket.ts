import { getCategoryById } from '@dmm/core/data/categories';
import type { CategoryDef, Transaction } from '@dmm/core/types/finance';

export const kindCode = { income: 1, expense: 2, transfer: 3 };
export const maxRustPacketBytes = 32 * 1024 * 1024;
const fixedRowBytes = 66; // kind, flags, four i64 values, eight u32 text lengths
const cacheLimit = 512;
const turnBudgetMs = 6;
const loneSurrogate = /[\uD800-\uDFFF]/u;

export const isRustSearchText = (value: string) => !loneSurrogate.test(value);

class PacketWriter {
  private bytes = new Uint8Array(8);
  private view = new DataView(this.bytes.buffer);
  private length = 0;
  private readonly encoder = new TextEncoder();
  private readonly repeated = new Map<string, Uint8Array>();

  constructor(rowCount: number) {
    this.reserve(Math.min(4 * 1024 * 1024, 8 + rowCount * (fixedRowBytes + 32)));
    this.u32(0x4d464932); // MFI2, caller-normalized fields
    this.u32(rowCount);
  }

  private reserve(bytes: number) {
    const needed = this.length + bytes;
    if (needed <= this.bytes.length) return;
    if (needed > maxRustPacketBytes) throw new RangeError('Finance packet is too large');
    const next = new Uint8Array(Math.min(maxRustPacketBytes, Math.max(needed, this.bytes.length * 2)));
    next.set(this.bytes);
    this.bytes = next;
    this.view = new DataView(next.buffer);
  }

  byte(value: number) {
    this.reserve(1);
    this.bytes[this.length++] = value;
  }

  private u32(value: number) {
    this.reserve(4);
    this.view.setUint32(this.length, value);
    this.length += 4;
  }

  int(value: number) {
    this.reserve(8);
    this.view.setInt32(this.length, Math.floor(value / 0x100000000));
    this.view.setUint32(this.length + 4, value >>> 0);
    this.length += 8;
  }

  text(value?: string, normalized = true, reusable = false) {
    if (!value) {
      this.u32(0);
      return;
    }
    if (!isRustSearchText(value)) throw new RangeError('Finance text is not well-formed Unicode');
    const key = reusable && value.length <= 128 ? (normalized ? 'N' : 'D') + value : undefined;
    let encoded = key === undefined ? undefined : this.repeated.get(key);
    if (!encoded) {
      encoded = this.encoder.encode(normalized ? value.normalize('NFKC').toLocaleLowerCase() : value);
      if (key !== undefined && this.repeated.size < cacheLimit) this.repeated.set(key, encoded);
    }
    this.u32(encoded.length);
    this.reserve(encoded.length);
    this.bytes.set(encoded, this.length);
    this.length += encoded.length;
  }

  finish() {
    return this.bytes.subarray(0, this.length);
  }
}

export async function encodeRustFinancePacket(
  rows: readonly Transaction[],
  customCategories: readonly CategoryDef[] | undefined,
  accountNames: Readonly<Record<string, string>>,
  signal?: AbortSignal,
): Promise<Uint8Array | null> {
  if (typeof TextEncoder !== 'function' || rows.length > (maxRustPacketBytes - 8) / fixedRowBytes) return null;
  let absoluteTotal = 0;
  const categories = new Map<string, string>();
  try {
    const writer = new PacketWriter(rows.length);
    let turnEnd = performance.now() + turnBudgetMs;
    for (let position = 0; position < rows.length; position++) {
      if (position % 64 === 0 && performance.now() >= turnEnd) {
        await new Promise<void>((resolve) => setTimeout(resolve, 0));
        turnEnd = performance.now() + turnBudgetMs;
      }
      if (signal?.aborted) return null;
      const row = rows[position];
      const kind = kindCode[row.type];
      if (!kind) return null;
      writer.byte(kind);
      writer.byte(Number(Boolean(row.advance)) | (Number(Boolean(row.reimbursementOf)) << 1));
      for (const amount of [row.amount, row.transferFee ?? 0, row.platformTransferFee ?? 0, row.fxConversionFee ?? 0]) {
        if (!Number.isSafeInteger(amount)) return null;
        absoluteTotal += Math.abs(amount);
        if (!Number.isSafeInteger(absoluteTotal)) return null;
        writer.int(amount);
      }
      let category = categories.get(row.categoryId);
      if (category === undefined) {
        category = getCategoryById(row.categoryId, customCategories).name;
        categories.set(row.categoryId, category);
      }
      writer.text(row.date, false, true);
      writer.text(row.title);
      writer.text(row.memo);
      writer.text(row.counterparty);
      writer.text(row.accountingSubject);
      writer.text(category, true, true);
      writer.text(accountNames[row.accountId], true, true);
      writer.text(row.toAccountId ? accountNames[row.toAccountId] : undefined, true, true);
    }
    return writer.finish();
  } catch {
    return null;
  }
}
