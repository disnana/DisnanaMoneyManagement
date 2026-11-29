import { beforeEach, describe, expect, it, vi } from 'vitest';

const device = vi.hoisted(() => ({ getItem: vi.fn(), setItem: vi.fn(), alert: vi.fn() }));
vi.mock('./kv', () => ({ kv: device }));
vi.mock('react-native', () => ({ Alert: { alert: device.alert }, Platform: { OS: 'android' } }));

const key = 'dmm_receipt_diagnostics';
const op = { method: 'POST', path: '/v1/ai/receipt-jobs/private-job-id' };

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  const stored = new Map();
  device.getItem.mockReset().mockImplementation(name => stored.get(name) ?? null);
  device.setItem.mockReset().mockImplementation((name, value) => stored.set(name, value));
});

describe('opt-in AI receipt diagnostics', () => {
  it('does not collect on a fresh install or when preferences are unreadable', async () => {
    let diagnostics = await import('./receiptDiagnostics');
    expect(diagnostics.getReceiptDiagnosticsEnabled()).toBe(false);
    expect(diagnostics.beginReceiptTrace(op, 'challenge', 'a')).toBeUndefined();
    expect(device.setItem).not.toHaveBeenCalled();

    vi.resetModules();
    device.getItem.mockImplementation(() => { throw new Error('database unavailable'); });
    diagnostics = await import('./receiptDiagnostics');
    expect(diagnostics.getReceiptDiagnosticsEnabled()).toBe(false);
    expect(diagnostics.beginReceiptTrace(op, 'request', 'a')).toBeUndefined();
  });

  it('stores only the setting and starts with an empty log after a restart', async () => {
    let diagnostics = await import('./receiptDiagnostics');
    diagnostics.setReceiptDiagnosticsEnabled(true);
    expect(diagnostics.getReceiptDiagnosticsEnabled()).toBe(true);
    expect(device.setItem).toHaveBeenCalledExactlyOnceWith(key, 'on');

    const trace = diagnostics.beginReceiptTrace(op, 'challenge', 'a');
    trace('http_error', { status: 503, headers: new Headers({
      'CF-Ray': 'aabbccddeeff0011-KIX',
      'Authorization': 'never-record',
    }) });
    const [line] = diagnostics.getReceiptDiagnostics();
    expect(line).toMatch(/upload\/challenge node=a \d+ms http_error HTTP=503 ray=aabbccddeeff0011-KIX$/);
    expect(line).not.toContain('private-job-id');
    expect(line).not.toContain('never-record');
    expect(device.setItem).toHaveBeenCalledTimes(1);

    vi.resetModules();
    diagnostics = await import('./receiptDiagnostics');
    expect(diagnostics.getReceiptDiagnosticsEnabled()).toBe(true);
    expect(diagnostics.getReceiptDiagnostics()).toEqual([]);
  });

  it('clears entries and discards in-flight traces when disabled', async () => {
    const diagnostics = await import('./receiptDiagnostics');
    diagnostics.setReceiptDiagnosticsEnabled(true);
    diagnostics.beginReceiptTrace(op, 'challenge', 'a')('ok');
    const outstanding = diagnostics.beginReceiptTrace(op, 'request', 'a');
    diagnostics.setReceiptDiagnosticsEnabled(false);
    diagnostics.setReceiptDiagnosticsEnabled(true);
    outstanding('ok');
    expect(device.setItem.mock.calls).toEqual([[key, 'on'], [key, 'off'], [key, 'on']]);
    expect(diagnostics.getReceiptDiagnostics()).toEqual([]);
  });

  it('keeps only 40 recent entries while enabled', async () => {
    const diagnostics = await import('./receiptDiagnostics');
    diagnostics.setReceiptDiagnosticsEnabled(true);
    for (let i = 0; i < 41; i++) {
      diagnostics.beginReceiptTrace(op, 'request', `node-${i}`)('ok');
    }
    const entries = diagnostics.getReceiptDiagnostics();
    expect(entries).toHaveLength(40);
    expect(entries[0]).toContain('node=node-1 ');
    expect(entries[39]).toContain('node=node-40 ');
  });

  it('stops collecting for the current run even if saving the off setting fails', async () => {
    const diagnostics = await import('./receiptDiagnostics');
    diagnostics.setReceiptDiagnosticsEnabled(true);
    diagnostics.beginReceiptTrace(op, 'challenge', 'a')('ok');
    device.setItem.mockImplementation(() => { throw new Error('disk full'); });
    diagnostics.setReceiptDiagnosticsEnabled(false);
    expect(diagnostics.getReceiptDiagnosticsEnabled()).toBe(false);
    expect(diagnostics.getReceiptDiagnostics()).toEqual([]);
    expect(diagnostics.beginReceiptTrace(op, 'request', 'a')).toBeUndefined();
    expect(device.alert).toHaveBeenCalledTimes(1);
  });
});
