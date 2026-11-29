import { useEffect, useSyncExternalStore } from 'react';

type DraftRoute = { pathname: '/add'; params: { receiptImportId: string } };
let draftId: string | null = null;
const listeners = new Set<() => void>();

function setDraft(id: string | null) {
  draftId = id;
  for (const listener of listeners) listener();
}

export const Stack = { Screen: () => null };
export const router = { push: (route: DraftRoute) => setDraft(route.params.receiptImportId) };
export const closeDraft = () => setDraft(null);
export const useFocusEffect = (effect: () => void | (() => void)) => useEffect(effect, []);
export function usePreviewDraft() {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  }, () => draftId);
}
