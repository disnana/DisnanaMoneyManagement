export type CreditLot = { amount: number; expires_at_ms?: number };
export type CreditActivity = {
  id: string;
  at_ms: number;
  wallet_revision?: number;
  operation: { kind: 'grant' | 'spend' | 'reverse' | 'expire'; amount: number; expired_lots?: CreditLot[] };
};

export function creditTimestamp(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= 8.64e15;
}

export function readCreditLots(value: unknown): CreditLot[] | null {
  if (!Array.isArray(value)) return null;
  return value.filter((lot): lot is CreditLot => lot && Number.isSafeInteger(lot.amount) && lot.amount >= 0 &&
    (lot.expires_at_ms === undefined || creditTimestamp(lot.expires_at_ms)));
}

export function readCreditHistory(value: unknown): CreditActivity[] | null {
  if (!Array.isArray(value)) return null;
  return value.filter((item): item is CreditActivity => item && typeof item.id === 'string' &&
    creditTimestamp(item.at_ms) &&
    (item.wallet_revision === undefined || Number.isSafeInteger(item.wallet_revision) && item.wallet_revision >= 0) &&
    ['grant', 'spend', 'reverse', 'expire'].includes(item.operation?.kind) &&
    Number.isSafeInteger(item.operation?.amount) && item.operation.amount >= 0).map(item => {
    const expired = readCreditLots(item.operation.expired_lots);
    return expired ? { ...item, operation: { ...item.operation, expired_lots: expired } } : item;
  });
}

export function readCreditHistoryCursor(value: unknown) {
  return typeof value === 'string' && /^[A-Za-z0-9_-]{39,208}$/.test(value) ? value : null;
}

export type CreditHistoryRow = {
  id: string;
  at: number;
  kind: CreditActivity['operation']['kind'];
  amount: number;
};

export function creditHistoryRows(
  history: readonly CreditActivity[],
  unarchived: readonly CreditLot[],
  throughAt: number | null,
): CreditHistoryRow[] {
  const rows: CreditHistoryRow[] = [];
  const expiryAmounts = new Map<number, number>();
  function addExpiredLots(lots: readonly CreditLot[]) {
    for (const { amount, expires_at_ms } of lots) {
      if (expires_at_ms && amount > 0) {
        expiryAmounts.set(expires_at_ms, (expiryAmounts.get(expires_at_ms) ?? 0) + amount);
      }
    }
  }

  addExpiredLots(unarchived);
  for (const { id, at_ms: at, operation: { kind, amount, expired_lots } } of history) {
    if (kind === 'expire' && expired_lots?.some(lot => lot.expires_at_ms && lot.amount > 0)) {
      addExpiredLots(expired_lots);
    } else {
      rows.push({ id: `activity:${kind}:${id}`, at, kind, amount });
    }
  }
  for (const [at, amount] of expiryAmounts) rows.push({ id: `expiry:${at}`, at, kind: 'expire', amount });
  // Older unread rows can sort before expiries bundled into more recent writes.
  // Wait until the cursor has passed their real dates before showing those expiries.
  return rows.filter(row => throughAt === null || row.at >= throughAt)
    .sort((left, right) => right.at - left.at || left.id.localeCompare(right.id));
}
