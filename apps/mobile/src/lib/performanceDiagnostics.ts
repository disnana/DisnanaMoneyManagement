import { useSyncExternalStore } from 'react';
import Constants, { ExecutionEnvironment } from 'expo-constants';
import { Platform } from 'react-native';

export const developerSettingsAvailable = Platform.OS !== 'web' &&
  Constants.executionEnvironment !== ExecutionEnvironment.StoreClient &&
  (__DEV__ || Constants.expoConfig?.extra?.maneRustDiagnostics === true);

const logLimit = 30;
const tabNames = { home: 'ホーム', transactions: '取引', analytics: '分析', accounts: '口座' };
type Tab = keyof typeof tabNames;
type Sample = { tab: Tab; elapsedMs: number };
type Diagnostics = { enabled: boolean; samples: readonly Sample[] };

let snapshot: Diagnostics = { enabled: false, samples: [] };
let pending: { tab: Tab; start: number } | undefined;
const listeners = new Set<() => void>();

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

function publish(next: Diagnostics) {
  snapshot = next;
  listeners.forEach((listener) => listener());
}

const getSnapshot = () => snapshot;
export const usePerformanceDiagnostics = () => useSyncExternalStore(subscribe, getSnapshot, getSnapshot);

export function setPerformanceDiagnosticsEnabled(enabled: boolean) {
  if (!developerSettingsAvailable || snapshot.enabled === enabled) return;
  pending = undefined;
  publish({ ...snapshot, enabled });
}

export function clearPerformanceSamples() {
  pending = undefined;
  if (snapshot.samples.length) publish({ ...snapshot, samples: [] });
}

export function startTabTiming(tab: Tab) {
  if (!snapshot.enabled) return;
  pending = { tab, start: performance.now() };
}

export function finishTabTiming(tab: string) {
  if (!pending || pending.tab !== tab) return;
  const elapsedMs = performance.now() - pending.start;
  pending = undefined;
  if (elapsedMs < 0 || elapsedMs > 5000) return;
  publish({ ...snapshot, samples: [{ tab, elapsedMs }, ...snapshot.samples].slice(0, logLimit) });
}

export function formatPerformanceSample(sample: Sample) {
  return `${tabNames[sample.tab]}  ${sample.elapsedMs.toFixed(1)} ms`;
}
