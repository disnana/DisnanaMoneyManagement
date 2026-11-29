import { readPreference, savePreference } from './preferences';

type ReceiptOperation = { method: string; path: string };
type TracePhase = 'challenge' | 'request' | 'result';
type TraceOutcome = 'ok' | 'http_error' | 'timeout' | 'cancelled' | 'network_error' | 'invalid_response';
type ResponseSummary = { status: number; headers?: { get(name: string): string | null } };

const limit = 40;
const preference = 'dmm_receipt_diagnostics';
export const receiptProbePath = '/v1/ai/receipt-jobs/diagnostic-probe';
const listeners = new Set<() => void>();
let entries: readonly string[] = [];
let generation = 0;
let enabled: boolean | undefined;

export function subscribeReceiptDiagnostics(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function getReceiptDiagnostics() {
  return entries;
}

export function getReceiptDiagnosticsEnabled() {
  return enabled ??= readPreference(preference) === 'on';
}

export function setReceiptDiagnosticsEnabled(value: boolean) {
  if (!value) {
    enabled = false;
    clearReceiptDiagnostics();
    savePreference(preference, 'off');
  } else if (!getReceiptDiagnosticsEnabled() && savePreference(preference, 'on')) {
    enabled = true;
    clearReceiptDiagnostics();
  }
}

export function clearReceiptDiagnostics() {
  generation++;
  entries = [];
  for (const listener of listeners) listener();
}

export function beginReceiptTrace(op: ReceiptOperation, phase: TracePhase, issuer?: string) {
  let operation: 'config' | 'upload' | 'poll' | 'probe';
  if (op.path === receiptProbePath) operation = 'probe';
  else if (op.path === '/v1/ai/receipt-config') operation = 'config';
  else if (op.path.startsWith('/v1/ai/receipt-jobs/')) operation = op.method === 'POST' ? 'upload' : 'poll';
  else return undefined;
  if (!getReceiptDiagnosticsEnabled()) return undefined;

  const node = issuer && /^[A-Za-z0-9_-]{1,64}$/.test(issuer) ? issuer : '-';
  const at = new Date().toISOString();
  const started = performance.now();
  const version = generation;
  return (outcome: TraceOutcome, response?: ResponseSummary) => {
    if (version !== generation) return;
    const elapsed = Math.round(performance.now() - started);
    const ray = response?.headers?.get('cf-ray');
    const code = response?.status;
    const status = code && Number.isInteger(code) && code >= 100 && code <= 599 ? ` HTTP=${code}` : '';
    const correlation = ray && /^[a-f0-9]{16,32}(?:-[A-Z]{3})?$/i.test(ray) ? ` ray=${ray}` : '';
    entries = [...entries.slice(1 - limit), `${at} ${operation}/${phase} node=${node} ${elapsed}ms ${outcome}${status}${correlation}`];
    for (const listener of listeners) listener();
  };
}
