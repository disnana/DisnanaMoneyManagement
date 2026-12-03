import { useSyncExternalStore } from 'react';
import Constants, { ExecutionEnvironment } from 'expo-constants';
import { Platform } from 'react-native';

export const developerSettingsAvailable = Platform.OS !== 'web' &&
  Constants.executionEnvironment !== ExecutionEnvironment.StoreClient &&
  (__DEV__ || Constants.expoConfig?.extra?.maneRustDiagnostics === true);

const logLimit = 30;
const tabNames = { home: 'ホーム', transactions: '取引', analytics: '分析', accounts: '口座' };
type Tab = keyof typeof tabNames;
const searchLabels = {
  typescript: '検索・TypeScript',
  rustIndex: '索引作成・Rust',
  rustSearch: '検索・Rust',
};
type SearchStage = keyof typeof searchLabels;
type Sample = { tab: Tab; elapsedMs: number } | { stage: SearchStage; rowCount: number; elapsedMs: number };
type Diagnostics = { enabled: boolean; rustSearchEnabled: boolean; samples: readonly Sample[] };
type TimingStart = { session: number; time: number };
type TimingResult = { session: number; elapsedMs: number };

let snapshot: Diagnostics = { enabled: false, rustSearchEnabled: true, samples: [] };
let session = 0;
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

const getRustSearchEnabled = () => snapshot.rustSearchEnabled;
export const useRustSearchEnabled = () => useSyncExternalStore(subscribe, getRustSearchEnabled, getRustSearchEnabled);

export function setRustSearchEnabled(rustSearchEnabled: boolean) {
  if (!developerSettingsAvailable || snapshot.rustSearchEnabled === rustSearchEnabled) return;
  publish({ ...snapshot, rustSearchEnabled });
}

export function setPerformanceDiagnosticsEnabled(enabled: boolean) {
  if (!developerSettingsAvailable || snapshot.enabled === enabled) return;
  pending = undefined;
  session += 1;
  publish({ ...snapshot, enabled });
}

export function clearPerformanceSamples() {
  pending = undefined;
  session += 1;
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
  recordSample({ tab, elapsedMs });
}

function recordSample(sample: Sample) {
  publish({ ...snapshot, samples: [sample, ...snapshot.samples].slice(0, logLimit) });
}

export function startSearchTiming(): TimingStart | undefined {
  if (snapshot.enabled) return { session, time: performance.now() };
}

export function finishSearchTiming(start: TimingStart | undefined): TimingResult | undefined {
  if (!start || !snapshot.enabled || start.session !== session) return;
  const elapsedMs = performance.now() - start.time;
  if (Number.isFinite(elapsedMs) && elapsedMs >= 0) return { session, elapsedMs };
}

export function recordSearchTiming(stage: SearchStage, rowCount: number, result: TimingResult | undefined) {
  if (result && snapshot.enabled && result.session === session) {
    recordSample({ stage, rowCount, elapsedMs: result.elapsedMs });
  }
}

export function formatPerformanceSample(sample: Sample) {
  const label = 'tab' in sample ? tabNames[sample.tab] : `${searchLabels[sample.stage]}（${sample.rowCount}件）`;
  return `${label}  ${sample.elapsedMs.toFixed(1)} ms`;
}
