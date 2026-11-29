const listeners = new Set<() => void>();
let enabled = false;
let entries: readonly string[] = [];

function publish() {
  for (const listener of listeners) listener();
}

export function subscribeReceiptDiagnostics(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
export const getReceiptDiagnostics = () => entries;
export const getReceiptDiagnosticsEnabled = () => enabled;

export function setReceiptDiagnosticsEnabled(value: boolean) {
  enabled = value;
  clearReceiptDiagnostics();
}
export function clearReceiptDiagnostics() {
  entries = [];
  publish();
}
export function recordSampleDiagnostic() {
  if (!enabled) return;
  entries = [`${new Date().toISOString()} preview/challenge node=sample-node 28ms ok HTTP=200`];
  publish();
}
