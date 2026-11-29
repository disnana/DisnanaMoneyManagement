import { useSyncExternalStore } from 'react';
import { recordSampleDiagnostic } from './diagnostics';

const listeners = new Set<() => void>();
const sampleAccount = {
  signedIn: true, accountId: 'preview-account', issuerNodeID: 'sample-node',
  credits: 920, lots: [{ amount: 920, expires_at_ms: null }],
  expiredLots: [], history: [], historyCursor: null, historyThroughAt: null,
  historyLoadingMore: false, historyError: false, busy: false, message: null as string | null,
};
let state = sampleAccount;

function publish(update: Partial<typeof sampleAccount>) {
  state = { ...state, ...update };
  for (const listener of listeners) listener();
}

export const accountAvailable = true;
export const refreshAndroidAccount = async () => publish({ message: 'サンプルのアカウント情報を更新しました。' });
export const loadMoreAndroidCreditHistory = async () => {};
export const signInAndroidAccount = async () => publish({ signedIn: true, message: null });
export const signOutAndroidAccount = async () => publish({ signedIn: false, message: null });
export const checkAndroidReceiptUpload = async () => recordSampleDiagnostic();

export function useAndroidAccount() {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  }, () => state);
}
