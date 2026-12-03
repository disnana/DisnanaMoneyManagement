import { requireOptionalNativeModule } from 'expo';
import type { CategoryDef, Transaction, TransactionType } from '@dmm/core/types/finance';
import { encodeRustFinancePacket, isRustSearchText, kindCode } from './rustFinancePacket';

interface NativeFinance {
  open(packet: Uint8Array): Promise<string>;
  cashFlow(handle: string, from: string, through: string): Promise<string[]>;
  search(handle: string, query: string, type: number, from: string, through: string,
    offset: number, limit: number): Promise<number[]>;
  close(handle: string): Promise<void>;
}

const native = requireOptionalNativeModule<NativeFinance>('ManeFinance');
export const rustFinanceAvailable = native !== null;

export type RustFinanceSearch = {
  type?: TransactionType;
  from?: string;
  through?: string;
  offset?: number;
  limit?: number;
};

export interface RustFinanceIndex {
  search(normalizedQuery: string, options?: RustFinanceSearch): Promise<number[] | null>;
  cashFlow(from?: string, through?: string): Promise<{ income: number; expense: number; net: number } | null>;
  close(): Promise<void>;
}

export async function openRustFinanceIndex(
  rows: readonly Transaction[],
  customCategories: readonly CategoryDef[] | undefined,
  accountNames: Readonly<Record<string, string>>,
  signal?: AbortSignal,
): Promise<RustFinanceIndex | null> {
  if (!native || signal?.aborted) return null;
  const packet = await encodeRustFinancePacket(rows, customCategories, accountNames, signal);
  if (!packet || signal?.aborted) return null;

  let handle: string;
  try {
    handle = await native.open(packet);
  } catch {
    return null;
  }
  const close = async () => {
    if (!handle) return;
    const previous = handle;
    handle = '';
    await native.close(previous).catch(() => {});
  };
  if (signal?.aborted) {
    await close();
    return null;
  }

  return {
    async search(query, { type, from = '', through = '', offset = 0, limit = rows.length } = {}) {
      if (!handle || !isRustSearchText(query) || !Number.isInteger(offset) || !Number.isInteger(limit) ||
        offset < 0 || limit < 0 || offset > 0x7fffffff || limit > 0x7fffffff) return null;
      try {
        return await native.search(handle, query, type ? kindCode[type] : 0, from, through, offset, Math.min(limit, rows.length));
      } catch {
        return null;
      }
    },
    async cashFlow(from = '', through = '') {
      if (!handle) return null;
      try {
        const [income, expense, net] = (await native.cashFlow(handle, from, through)).map(Number);
        return [income, expense, net].every(Number.isSafeInteger) ? { income, expense, net } : null;
      } catch {
        return null;
      }
    },
    close,
  };
}
