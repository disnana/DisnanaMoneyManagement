import { createHash } from 'node:crypto';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  fetch: vi.fn(),
  deleteFile: vi.fn(),
  device: { loadSession: vi.fn(), saveSession: vi.fn(), signChallenge: vi.fn(), clearGoogleState: vi.fn() },
}));
vi.mock('expo', () => ({ requireOptionalNativeModule: () => mocks.device }));
vi.mock('expo-file-system', () => ({
  Paths: { cache: { uri: 'file:///app/cache/' } },
  File: class {
    constructor(uri) { this.uri = uri; }
    exists = true;
    delete() { mocks.deleteFile(this.uri); }
  },
}));
vi.mock('expo/fetch', () => ({ fetch: mocks.fetch }));
vi.mock('expo-constants', () => ({
  default: { expoConfig: { extra: { maneAuth: { entry: 'https://auth.test' } } } },
}));
vi.mock('react', () => ({ useSyncExternalStore: (_subscribe, snapshot) => snapshot() }));
vi.mock('react-native', () => ({ Platform: { OS: 'android' } }));
vi.mock('./preferences', () => ({ readPreference: () => null, savePreference: () => true }));
vi.mock('@noble/hashes/sha2.js', async () => {
  const { createHash } = await import('node:crypto');
  return { sha256: (bytes) => createHash('sha256').update(bytes).digest() };
});
vi.mock('@noble/hashes/utils.js', () => ({
  bytesToHex: (bytes) => Buffer.from(bytes).toString('hex'),
  utf8ToBytes: (value) => new TextEncoder().encode(value),
}));

const origin = 'https://node-a.test';
const jobID = 'client-job-42';
const jobPath = '/v1/ai/receipt-jobs/' + jobID;
const config = {
  price_version: 'staging-1', credits_per_image: 2, max_groups: 4, max_images_per_group: 4, max_total_images: 8,
  max_image_bytes: 100_000, max_total_image_bytes: 500_000, max_image_pixels: 200_000, max_json_bytes: 700_000,
};
const modes = [
  { id: 'standard', price_version: 'staging-1', max_wait_seconds: 300, millicredits_per_image: 2_000 },
  { id: 'background', price_version: 'staging-background', max_wait_seconds: 28_800, millicredits_per_image: 750 },
  { id: 'batch', price_version: 'staging-batch', max_wait_seconds: 86_400, millicredits_per_image: 400 },
];
const input = {
  maximum_credit: 2, price_version: 'staging-1', request: {
    groups: [{ id: 'folder-1', images: [{ id: 'image-1', mime_type: 'image/jpeg', data: 'abcd' }] }],
  },
};
const job = {
  id: jobID, state: 'PROCESSING', accepted: true, settled: false, price_version: config.price_version,
  maximum_credit: 2, final_credit: null, groups: [{ id: 'folder-1', state: 'PROCESSING' }],
};
const session = {
  issuer_node_id: 'a', origin, session_id: 'session-a', access_token: 'access-a', refresh_token: 'refresh-a',
  expires_at: Math.floor(Date.now() / 1000) + 3600,
};

function challenge(init, node) {
  const { operation } = JSON.parse(init.body);
  return Response.json({
    challenge: 'challenge', request_id: 'proof-request', issuer_node_id: node,
    expires_in_ms: operation.method === 'POST' && operation.path === jobPath ? 60_000 : 5_000,
  });
}

beforeEach(() => {
  vi.resetModules();
  mocks.fetch.mockReset();
  mocks.deleteFile.mockReset();
  mocks.device.signChallenge.mockReset().mockResolvedValue('device-signature');
  mocks.device.loadSession.mockReset().mockResolvedValue(JSON.stringify(session));
  mocks.device.saveSession.mockReset().mockResolvedValue(undefined);
});

it('accepts legacy ATM results and validates the optional structured transfer', async () => {
  const { isReceiptJob } = await import('./androidReceiptClient');
  const atm = {
    document_type: 'atm_statement', status: 'success', quality_reason: null, source_image_ids: ['image-1'],
    merchant: null, date: null, currency: 'JPY', subtotal_minor: null, discount_minor: null, tax_minor: null,
    total_minor: null, items: [], payments: [],
  };
  const validate = (document) => isReceiptJob({
    ...job, state: 'COMPLETED', settled: true,
    groups: [{ id: 'folder-1', state: 'COMPLETED', result: { documents: [document] } }],
  }, jobID);
  const transfer = { direction: 'withdrawal', amount_minor: 2_000, fee_minor: null };
  expect(validate(atm)).toBe(true);
  expect(validate({ ...atm, atm_transfer: null })).toBe(true);
  expect(validate({ ...atm, atm_transfer: transfer })).toBe(true);
  expect(validate({ ...atm, atm_transfer: { ...transfer, fee_minor: 0 } })).toBe(true);
  expect(validate({ ...atm, atm_transfer: { ...transfer, direction: 'payment' } })).toBe(false);
  expect(validate({ ...atm, atm_transfer: { ...transfer, amount_minor: 0 } })).toBe(false);
  expect(validate({ ...atm, atm_transfer: { ...transfer, fee_minor: -1 } })).toBe(false);
  expect(validate({ ...atm, status: 'partial', atm_transfer: transfer })).toBe(false);
  expect(validate({ ...atm, document_type: 'itemized_receipt', atm_transfer: transfer })).toBe(false);
});

describe('authenticated Android receipt jobs', () => {
  it('tests the upload challenge on the assigned node without signing or sending a job', async () => {
    const { checkAndroidReceiptUpload } = await import('./androidAccount');
    const { getReceiptDiagnostics, receiptProbePath, setReceiptDiagnosticsEnabled } = await import('./receiptDiagnostics');
    setReceiptDiagnosticsEnabled(true);
    mocks.fetch.mockImplementation(async (url, init) => {
      expect(url).toBe(origin + '/auth/challenge');
      expect(init.headers.Authorization).toBe('Bearer access-a');
      expect(JSON.parse(init.body).operation).toEqual({
        method: 'POST', path: receiptProbePath, body_sha256: createHash('sha256').update('').digest('hex'),
      });
      return Response.json({
        challenge: 'probe-proof', request_id: 'probe-request', issuer_node_id: 'a', expires_in_ms: 60_000,
      });
    });
    await checkAndroidReceiptUpload();
    expect(mocks.fetch).toHaveBeenCalledTimes(1);
    expect(mocks.device.signChallenge).not.toHaveBeenCalled();
    expect(getReceiptDiagnostics()).toEqual([expect.stringMatching(/probe\/challenge node=a \d+ms ok HTTP=200/)]);
  });

  it('uses the assigned node, 60-second upload proof and a stable job path', async () => {
    mocks.fetch.mockImplementation(async (url, init) => {
      expect(String(url)).toMatch(/^https:\/\/node-a\.test\//);
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      if (url.endsWith('/receipt-config')) return Response.json(config);
      expect(url).toBe(origin + jobPath);
      expect(init.headers['X-Mane-Device-Signature']).toBe('device-signature');
      expect(init.headers['Authorization']).toBe('Bearer access-a');
      if (init.method === 'POST') {
        expect(init.body).toBe(JSON.stringify(input));
        return Response.json(job, { status: 202 });
      }
      return Response.json({ ...job, state: 'PARTIAL', settled: true, final_credit: 1 });
    });
    const api = await import('./androidReceiptClient');
    expect(await api.getReceiptConfig()).toEqual(config);
    expect(await api.submitReceiptJob(jobID, input)).toEqual(job);
    const result = await api.getReceiptJob(jobID);
    expect(api.isReceiptJobTerminal(result.state)).toBe(true);
    expect(api.isReceiptJobTerminal('SUBMISSION_UNKNOWN')).toBe(false);
  });

  it('never replays an upload that may have committed and retrieves it by the same ID', async () => {
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      expect(url).toBe(origin + jobPath);
      if (init.method === 'POST') throw new TypeError('connection dropped after upload');
      return Response.json(job);
    });
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({ mayHaveCommitted: true });
    await expect(api.getReceiptJob(jobID)).resolves.toEqual(job);
    expect(mocks.fetch.mock.calls.filter(([url, init]) => url === origin + jobPath && init.method === 'POST')).toHaveLength(1);
  });

  it('can sign an upload when its challenge takes more than four seconds', async () => {
    const api = await import('./androidReceiptClient');
    const { getReceiptDiagnostics, setReceiptDiagnosticsEnabled } = await import('./receiptDiagnostics');
    setReceiptDiagnosticsEnabled(true);
    let challengeStarted;
    const started = new Promise(resolve => { challengeStarted = resolve; });
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) {
        const response = new Promise((resolve, reject) => {
          const timer = setTimeout(() => resolve(challenge(init, 'a')), 4_500);
          init.signal.addEventListener('abort', () => {
            clearTimeout(timer);
            reject(new Error('challenge aborted'));
          }, { once: true });
        });
        challengeStarted();
        return response;
      }
      expect(url).toBe(origin + jobPath);
      return Response.json(job, { status: 202 });
    });

    vi.useFakeTimers();
    try {
      const outcome = expect(api.submitReceiptJob(jobID, input)).resolves.toEqual(job);
      await started;
      await vi.advanceTimersByTimeAsync(4_500);
      await outcome;
      expect(mocks.fetch.mock.calls.map(([url]) => url)).toEqual([origin + '/auth/challenge', origin + jobPath]);
      const report = getReceiptDiagnostics().join('\n');
      expect(report).toMatch(/upload\/challenge node=a \d+ms ok HTTP=200/);
      expect(report).toMatch(/upload\/request node=a \d+ms ok HTTP=202/);
      for (const secret of [jobID, session.session_id, session.access_token, 'device-signature', origin]) {
        expect(report).not.toContain(secret);
      }
    } finally {
      vi.useRealTimers();
    }
  });

  it('obtains a fresh challenge after a dropped connection and submits the image once', async () => {
    const api = await import('./androidReceiptClient');
    const { getReceiptDiagnostics, setReceiptDiagnosticsEnabled } = await import('./receiptDiagnostics');
    setReceiptDiagnosticsEnabled(true);
    const challengeUrl = origin + '/auth/challenge';
    let challenges = 0;
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url === challengeUrl) {
        challenges++;
        if (challenges === 1) throw new TypeError('connection closed');
        return challenge(init, 'a');
      }
      expect(url).toBe(origin + jobPath);
      expect(init.method).toBe('POST');
      expect(init.body).toBe(JSON.stringify(input));
      return Response.json(job, { status: 202 });
    });

    await expect(api.submitReceiptJob(jobID, input)).resolves.toEqual(job);
    expect(mocks.fetch.mock.calls.map(([url]) => url)).toEqual([challengeUrl, challengeUrl, origin + jobPath]);
    expect(mocks.device.signChallenge).toHaveBeenCalledTimes(1);
    expect(getReceiptDiagnostics().join('\n')).toMatch(/upload\/challenge node=a \d+ms network_error/);
  });

  it('records a challenge timeout before the image request and clears completed or outstanding traces', async () => {
    const api = await import('./androidReceiptClient');
    const { beginReceiptTrace, clearReceiptDiagnostics, getReceiptDiagnostics, setReceiptDiagnosticsEnabled } =
      await import('./receiptDiagnostics');
    setReceiptDiagnosticsEnabled(true);
    let challengeStarted;
    const started = new Promise(resolve => { challengeStarted = resolve; });
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url === 'https://auth.test/auth/node') return new Response(null, { status: 503 });
      expect(url).toBe(origin + '/auth/challenge');
      return new Promise((_, reject) => {
        init.signal.addEventListener('abort', () => reject(new Error('challenge aborted')), { once: true });
        challengeStarted();
      });
    });

    vi.useFakeTimers();
    try {
      const outcome = expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({ mayHaveCommitted: false });
      await started;
      await vi.advanceTimersByTimeAsync(12_000);
      await outcome;
      expect(getReceiptDiagnostics()).toEqual([
        expect.stringMatching(/upload\/challenge node=a \d+ms timeout$/),
        expect.stringMatching(/upload\/challenge node=a \d+ms timeout$/),
      ]);
      const outstanding = beginReceiptTrace({ method: 'POST', path: jobPath }, 'request', 'a');
      clearReceiptDiagnostics();
      outstanding('ok', new Response(null, { status: 202 }));
      expect(getReceiptDiagnostics()).toEqual([]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('bounds a stalled upload response body and checks the same job without posting again', async () => {
    const api = await import('./androidReceiptClient');
    let headersReceived;
    const started = new Promise(resolve => { headersReceived = resolve; });
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      expect(url).toBe(origin + jobPath);
      if (init.method === 'POST') {
        return { ok: true, status: 202, json: () => {
          headersReceived();
          return new Promise(() => {});
        } };
      }
      return Response.json(job);
    });

    vi.useFakeTimers();
    try {
      const outcome = expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({
        code: 'receipt_timeout', mayHaveCommitted: true,
      });
      await started;
      await vi.advanceTimersByTimeAsync(80_000);
      await outcome;
      await expect(api.getReceiptJob(jobID)).resolves.toEqual(job);
      expect(mocks.fetch.mock.calls.filter(([url, init]) => url === origin + jobPath && init.method === 'POST')).toHaveLength(1);
    } finally {
      vi.useRealTimers();
    }
  });

  it('checks a saved session with the gateway before sending receipt data to a direct node', async () => {
    const assigned = { ...session, issuer_node_id: 'b', origin: 'https://node-b.test', access_token: 'access-b' };
    mocks.device.loadSession.mockResolvedValue(JSON.stringify({ ...session, origin: undefined }));
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url === 'https://auth.test/auth/node') return Response.json({ id: 'b', origin: assigned.origin });
      if (url.endsWith('/auth/challenge')) return challenge(init, 'b');
      if (url === assigned.origin + '/auth/refresh') return Response.json(assigned);
      expect(url).toBe(assigned.origin + jobPath);
      expect(init.headers['Authorization']).toBe('Bearer access-b');
      return Response.json(job, { status: 202 });
    });
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob(jobID, input)).resolves.toEqual(job);
    const account = await import('./androidAccount');
    expect(account.useAndroidAccount().issuerNodeID).toBe('b');
  });

  it('passes through an explicit debit rejection and rejects invalid job IDs before fetching', async () => {
    mocks.fetch.mockImplementation(async (url, init) => url.endsWith('/auth/challenge')
      ? challenge(init, 'a') : Response.json({ error: 'insufficient_credit' }, { status: 402 }));
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob('../wrong', input)).rejects.toMatchObject({ status: 400 });
    expect(mocks.fetch).not.toHaveBeenCalled();
    await expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({
      status: 402, code: 'insufficient_credit', mayHaveCommitted: false,
    });
  });

  it('reassigns if the original receipt challenge fails before the upload is sent', async () => {
    const assigned = { ...session, issuer_node_id: 'b', origin: 'https://node-b.test', access_token: 'access-b' };
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url === origin + '/auth/challenge') return Response.json({}, { status: 503 });
      if (url === 'https://auth.test/auth/node') return Response.json({ id: 'b', origin: assigned.origin });
      if (url === assigned.origin + '/auth/challenge') return challenge(init, 'b');
      if (url === assigned.origin + '/auth/refresh') return Response.json(assigned);
      expect(url).toBe(assigned.origin + jobPath);
      expect(init.headers['Authorization']).toBe('Bearer access-b');
      return Response.json(job, { status: 202 });
    });
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob(jobID, input)).resolves.toEqual(job);
    expect(mocks.fetch.mock.calls.filter(([url]) => url.endsWith(jobPath))).toHaveLength(1);
  });

  it('keeps available and expired credit lots separate in account state', async () => {
    const lots = [{ amount: 1 }, { amount: 2, expires_at_ms: 3_000 }];
    const expiredLots = [{ amount: 8, expires_at_ms: 1_000 }];
    const history = [{ id: 'event-1', at_ms: 2_000, operation: { kind: 'expire', amount: 8, expired_lots: expiredLots } }];
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      if (url.endsWith('/v1/credits')) return Response.json({ available_credits: 3, lots, expired_lots: expiredLots, history });
      return Response.json({ subject: 'account-a' });
    });
    const account = await import('./androidAccount');
    await account.refreshAndroidAccount();
    expect(account.useAndroidAccount()).toMatchObject({ accountId: 'account-a', credits: 3, lots, expiredLots, history });
  });

  it('loads older credit history in date order without duplicating expiry archived during paging', async () => {
    const at = n => 1_790_000_000_000 + n * 1_000;
    const firstCursor = Buffer.from(`history:${String(at(3)).padStart(19, '0')}:recent`).toString('base64url');
    const secondCursor = Buffer.from(`history:${String(at(2)).padStart(19, '0')}:older`).toString('base64url');
    const grant = { id: 'recent', at_ms: at(3), operation: { kind: 'grant', amount: 10 } };
    const originalExpiry = { amount: 4, expires_at_ms: at(2) };
    const secondExpiry = { amount: 3, expires_at_ms: at(1) };
    const legacyArchive = { id: 'legacy-archive', at_ms: at(4), wallet_revision: 6, operation: {
      kind: 'expire', amount: 3, expired_lots: [secondExpiry],
    } };
    const newerArchive = { id: 'newer-archive', at_ms: at(3), wallet_revision: 8, operation: {
      kind: 'expire', amount: 4, expired_lots: [originalExpiry],
    } };
    const oldSpend = { id: 'older', at_ms: at(2), operation: { kind: 'spend', amount: 1 } };
    const oldestGrant = { id: 'oldest', at_ms: at(0), operation: { kind: 'grant', amount: 20 } };
    const historyPath = '/v1/credits/history';
    const cursors = [];
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      if (url.endsWith('/v1/credits')) {
        return Response.json({ available_credits: 10, history: [legacyArchive, grant], expired_lots: [originalExpiry],
          history_revision: 7, history_next_cursor: firstCursor, history_through_at_ms: at(3) });
      }
      if (url.endsWith(historyPath)) {
        expect(init.method).toBe('POST');
        expect(init.headers.Authorization).toBe('Bearer access-a');
        const { cursor } = JSON.parse(init.body);
        cursors.push(cursor);
        if (cursor === firstCursor) {
          return Response.json({ items: [newerArchive, grant, oldSpend], next_cursor: secondCursor, through_at_ms: at(2) });
        }
        return Response.json({ items: [oldestGrant] });
      }
      return Response.json({ subject: 'account-a' });
    });

    const account = await import('./androidAccount');
    const { creditHistoryRows } = await import('./creditHistory');
    const rows = () => {
      const current = account.getAndroidAccountSnapshot();
      return creditHistoryRows(current.history, current.expiredLots, current.historyThroughAt).map(({ kind, amount }) => [kind, amount]);
    };
    await account.refreshAndroidAccount();
    expect(rows()).toEqual([['grant', 10]]);
    await account.loadMoreAndroidCreditHistory();
    expect(rows()).toEqual([['grant', 10], ['spend', 1], ['expire', 4]]);
    await account.loadMoreAndroidCreditHistory();
    expect(rows()).toEqual([['grant', 10], ['spend', 1], ['expire', 4], ['expire', 3], ['grant', 20]]);
    expect(account.getAndroidAccountSnapshot().historyCursor).toBeNull();
    expect(cursors).toEqual([firstCursor, secondCursor]);
  });

  it('restores the verified account ID offline and carries it through node reassignment', async () => {
    mocks.device.loadSession.mockResolvedValue(JSON.stringify({ ...session, account_id: 'account-a' }));
    const assigned = { ...session, issuer_node_id: 'b', origin: 'https://node-b.test', access_token: 'access-b' };
    const account = await import('./androidAccount');
    await account.restoreAndroidAccount();
    expect(mocks.fetch).not.toHaveBeenCalled();
    expect(account.getAndroidAccountSnapshot()).toMatchObject({ signedIn: true, accountId: 'account-a' });
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url === origin + '/auth/challenge') return Response.json({}, { status: 503 });
      if (url === 'https://auth.test/auth/node') return Response.json({ id: 'b', origin: assigned.origin });
      if (url === assigned.origin + '/auth/challenge') return challenge(init, 'b');
      if (url === assigned.origin + '/auth/refresh') return Response.json({ ...assigned, account_id: 'unverified-reply' });
      if (url === assigned.origin + '/auth/logout') return new Response(null, { status: 204 });
      return Response.json(config);
    });
    const api = await import('./androidReceiptClient');
    await expect(api.getReceiptConfig()).resolves.toEqual(config);
    expect(JSON.parse(mocks.device.saveSession.mock.lastCall[0])).toMatchObject({ account_id: 'account-a', issuer_node_id: 'b' });
    await account.signOutAndroidAccount();
    expect(account.getAndroidAccountSnapshot()).toMatchObject({ signedIn: false, accountId: null });
    expect(mocks.device.saveSession.mock.lastCall[0]).toBeNull();
  });

  it('quotes and signs the selected mode once across separate documents', async () => {
    const modern = { ...config, modes };
    const groups = [
      { id: 'document-a', pages: [{ bytes: 3, type: 'image/png' }, { bytes: 4, type: 'image/jpeg' }] },
      { id: 'document-b', pages: [{ bytes: 5, type: 'image/jpeg' }] },
    ];
    const api = await import('./androidReceiptClient');
    const { buildReceiptInput } = await import('./receiptDraftFiles');
    const body = buildReceiptInput(groups, modern, 'batch');
    expect(body).toMatchObject({
      maximum_credit: 2, price_version: 'staging-batch', mode: 'batch',
      request: { groups: [
        { id: 'document-a', images: [{ id: 'g1-p1', mime_type: 'image/png', data: '' },
          { id: 'g1-p2', mime_type: 'image/jpeg', data: '' }] },
        { id: 'document-b', images: [{ id: 'g2-p1', mime_type: 'image/jpeg', data: '' }] },
      ] },
    });
    expect(api.quoteReceiptCredits(modern, 4, 'background')).toBe(3);
    expect(api.quoteReceiptCredits(modern, 1, 'batch')).toBe(1);
    expect(api.quoteReceiptCredits(modern, 0, 'batch')).toBe(0);
    expect(api.quoteReceiptCredits(modern, 3)).toBe(6);
    expect(() => api.quoteReceiptCredits(modern, 1.5, 'batch')).toThrow();
    expect(() => api.quoteReceiptCredits(modern, Number.MAX_SAFE_INTEGER, 'batch')).toThrow();
    const modeJob = { ...job, mode: 'batch', price_version: 'staging-batch' };
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) {
        const { operation } = JSON.parse(init.body);
        if (operation.method === 'POST') {
          expect(operation.body_sha256).toBe(createHash('sha256').update(JSON.stringify(body)).digest('hex'));
        }
        return challenge(init, 'a');
      }
      if (url.endsWith('/receipt-config')) return Response.json(modern);
      expect(init.body).toBe(JSON.stringify(body));
      return Response.json(modeJob, { status: 202 });
    });
    expect(api.getReceiptModes(await api.getReceiptConfig())).toEqual(modes);
    await expect(api.submitReceiptJob(jobID, body)).resolves.toEqual(modeJob);
    expect(api.isReceiptJob({ ...job, mode: 'unsupported' }, jobID)).toBe(false);
  });

  it('omits mode for legacy nodes and rejects invalid or duplicate tariffs', async () => {
    const api = await import('./androidReceiptClient');
    const { buildReceiptInput } = await import('./receiptDraftFiles');
    const groups = [{ id: 'document-a', pages: [{ bytes: 5, type: 'image/jpeg' }] }];
    expect(api.getReceiptModes(config)).toEqual([{ id: 'standard', price_version: 'staging-1', millicredits_per_image: 2_000 }]);
    expect(buildReceiptInput(groups, config, 'standard')).not.toHaveProperty('mode');
    expect(() => buildReceiptInput(groups, config, 'background')).toThrow();
    mocks.fetch.mockImplementation(async (url, init) => url.endsWith('/auth/challenge')
      ? challenge(init, 'a') : Response.json({ ...config, modes: [modes[0], modes[0]] }));
    await expect(api.getReceiptConfig()).rejects.toMatchObject({ code: 'invalid_receipt_response' });
    mocks.fetch.mockImplementation(async (url, init) => url.endsWith('/auth/challenge')
      ? challenge(init, 'a') : Response.json({ ...config, modes: [{ ...modes[0], millicredits_per_image: 1.5 }] }));
    await expect(api.getReceiptConfig()).rejects.toMatchObject({ code: 'invalid_receipt_response' });
  });

  it('rejects an upload prepared for a different signed-in account before fetching', async () => {
    mocks.device.loadSession.mockResolvedValue(JSON.stringify({ ...session, account_id: 'account-a' }));
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob(jobID, input, undefined, 'account-b')).rejects.toMatchObject({
      status: 401, code: 'account_changed', mayHaveCommitted: false,
    });
    expect(mocks.fetch).not.toHaveBeenCalled();
  });

  it('rejects a refresh response with a different session before the upload', async () => {
    mocks.device.loadSession.mockResolvedValue(JSON.stringify({ ...session, account_id: 'account-a', expires_at: 1 }));
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      expect(url).toBe(origin + '/auth/refresh');
      return Response.json({ ...session, session_id: 'other-session' });
    });
    const api = await import('./androidReceiptClient');
    await expect(api.submitReceiptJob(jobID, input, undefined, 'account-a')).rejects.toMatchObject({ mayHaveCommitted: false });
    expect(mocks.device.saveSession).not.toHaveBeenCalled();
    expect(mocks.fetch.mock.calls.filter(([url]) => url.endsWith(jobPath))).toHaveLength(0);
  });

  it('does not mark an unsent upload as uncertain when only its initial refresh failed', async () => {
    mocks.device.loadSession.mockResolvedValue(JSON.stringify({ ...session, expires_at: 1 }));
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      expect(url).toBe(origin + '/auth/refresh');
      throw new TypeError('refresh response lost');
    });
    const api = await import('./androidReceiptClient');
    vi.useFakeTimers();
    try {
      const outcome = expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({ mayHaveCommitted: false });
      await vi.advanceTimersByTimeAsync(10_000);
      await outcome;
      expect(mocks.fetch.mock.calls.filter(([url]) => url.endsWith(jobPath))).toHaveLength(0);
    } finally {
      vi.useRealTimers();
    }
  });

  it('treats only explicit intake pause as a definite server rejection', async () => {
    const api = await import('./androidReceiptClient');
    let paused = true;
    mocks.fetch.mockImplementation(async (url, init) => {
      if (url.endsWith('/auth/challenge')) return challenge(init, 'a');
      if (url.endsWith('/receipt-config')) return Response.json({ ...config, intake_paused: paused });
      return Response.json({ error: paused ? 'receipt_intake_paused' : 'temporarily_unavailable' }, { status: 503 });
    });
    expect(await api.getReceiptConfig()).toMatchObject({ intake_paused: true });
    await expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({ code: 'receipt_intake_paused', mayHaveCommitted: false });
    paused = false;
    await expect(api.submitReceiptJob(jobID, input)).rejects.toMatchObject({ code: 'temporarily_unavailable', mayHaveCommitted: true });
  });

  it('only removes canonical files under the app cache', async () => {
    const { removeReceiptFile } = await import('./receiptDraftFiles');
    for (const uri of ['content://photos/cache/receipt.jpg', 'file:///app/cache/../files/receipt.jpg',
      'file:///app/cache/nested%2F..%2F..%2Ffiles%2Freceipt.jpg', 'file:///app/cache-other/receipt.jpg',
      'file:///app/cache/']) removeReceiptFile(uri);
    removeReceiptFile('file:///app/cache/documents/receipt%20copy.jpg');
    expect(mocks.deleteFile.mock.calls).toEqual([['file:///app/cache/documents/receipt%20copy.jpg']]);
  });
});
