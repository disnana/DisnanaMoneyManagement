// hedge-simulation.mjs
// 認証Worker（apps/auth-worker/index.mjs）のログイン振り分けを、ダミーのノードで動かす模擬実験です。
// Hedged Requests の有無で、振り分けにかかる時間と上流へ送る本数がどう変わるかを比べます。
//
// 使い方（リポジトリのルートで実行。Node.js 22 で確認）:
//   node apps/auth-worker/bench/hedge-simulation.mjs
//
// ノードの応答時間はすべて仮定の値で、本番環境の実測値ではありません。
// タイマーを実際に待つので、結果はマシンによって数ms程度ぶれます。
import { createWorker } from '../index.mjs';

const nodeA = { id: 'node-a', origin: 'https://a.example.test' };
const nodeB = { id: 'node-b', origin: 'https://b.example.test' };

// Workerの署名鍵はその場で作ります（ダミーのノードは署名を検証しません）
const keys = await crypto.subtle.generateKey('Ed25519', true, ['sign', 'verify']);
const env = {
  MANE_AUTH_NODES: JSON.stringify([nodeA, nodeB]),
  MANE_WORKER_JWS_PRIVATE_KEY: Buffer.from(await crypto.subtle.exportKey('pkcs8', keys.privateKey)).toString('base64'),
};
const loginChallenge = JSON.stringify({
  operation: { method: 'POST', path: '/auth/google', body_sha256: 'a'.repeat(64) },
  device_public_key: 'fixture',
});
const ticket = node => Response.json({
  issuer_node_id: node.id, origin: node.origin, challenge: 'abc.xyz', request_id: 'a'.repeat(32), expires_in_ms: 5000,
});
const sleep = (ms, signal) => new Promise((resolve, reject) => {
  const id = setTimeout(resolve, ms);
  signal.addEventListener('abort', () => { clearTimeout(id); reject(signal.reason); });
});

// behaviour(node) が { kind: 'ok' | '502' | 'hang', ms } を返します。log には上流へ送った先を記録します
function fakeFetch(behaviour, log) {
  return async (url, { signal }) => {
    const node = url.startsWith(nodeA.origin) ? nodeA : nodeB;
    const b = behaviour(node);
    log.push(node.id);
    if (b.kind === 'hang') return new Promise((_, reject) => signal.addEventListener('abort', () => reject(signal.reason)));
    await sleep(b.ms, signal);
    return b.kind === '502' ? new Response(null, { status: 502 }) : ticket(node);
  };
}

// 新規ログインのチャレンジ要求を1回送り、かかった時間と上流へ送った本数を返します
// random の既定値 0.9 では、候補が node-a → node-b の順に並びます
async function login(behaviour, options, random = () => 0.9) {
  const log = [];
  const worker = createWorker({ fetchNode: fakeFetch(behaviour, log), random, ...options });
  const request = new Request('https://worker.example.test/auth/challenge', { method: 'POST', body: loginChallenge });
  const started = performance.now();
  const response = await worker.fetch(request, env, { waitUntil() {} });
  const ms = performance.now() - started;
  const body = response.status === 200 ? await response.json() : null;
  return { status: response.status, ms, issuer: body?.issuer_node_id ?? '-', requests: log.length };
}

const modes = [
  ['Hedgeあり', {}],                  // 既定値: 200msで2本目、1ノード700ms、全体1.5秒
  ['Hedgeなし', { hedgeMs: 60_000 }], // 2本目は、失敗するか1ノードの上限(700ms)に達するまで送らない
];
const median = xs => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)];
const percentile = (xs, q) => [...xs].sort((a, b) => a - b)[Math.min(xs.length - 1, Math.floor(q * xs.length))];

await login(() => ({ kind: 'ok', ms: 1 }), {}); // ウォームアップ

console.log('## 表1: 状況ごとの振り分け時間（5回の中央値）');
const scenarios = [
  ['両ノードとも40msで応答', () => ({ kind: 'ok', ms: 40 })],
  ['node-aが600msかかる', n => (n === nodeA ? { kind: 'ok', ms: 600 } : { kind: 'ok', ms: 40 })],
  ['node-aが無応答', n => (n === nodeA ? { kind: 'hang' } : { kind: 'ok', ms: 40 })],
  ['node-aがすぐ502を返す', n => (n === nodeA ? { kind: '502', ms: 30 } : { kind: 'ok', ms: 40 })],
  ['両ノードとも無応答', () => ({ kind: 'hang' })],
];
for (const [name, behaviour] of scenarios) {
  for (const [mode, options] of modes) {
    const runs = [];
    for (let i = 0; i < 5; i++) runs.push(await login(behaviour, options));
    const ms = Math.round(median(runs.map(r => r.ms)));
    console.log(`${name} | ${mode} | ${runs[0].status} | ${ms}ms | 応答: ${runs[0].issuer} | 上流 ${runs[0].requests}本`);
  }
}

// シードを固定した乱数（mulberry32）。遅延と並び順は実行前に全件ぶん作り、並行実行の順番に左右されないようにします
function mulberry32(seed) {
  return () => {
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

console.log('\n## 表2: 普段は30〜80ms、3%の確率で遅れる仮の分布で2,000回');
for (const [label, slowMs] of [['3%が800ms詰まる', 800], ['3%が400msで遅れて返る', 400]]) {
  const rand = mulberry32(42);
  const latency = () => (rand() < 0.03 ? slowMs : 30 + Math.floor(rand() * 50));
  const cases = Array.from({ length: 2000 }, () => ({ a: latency(), b: latency(), order: rand() }));
  for (const [mode, options] of modes) {
    const times = [];
    const requests = [];
    for (let i = 0; i < cases.length; i += 50) { // 50件ずつ並行に実行
      const batch = await Promise.all(cases.slice(i, i + 50).map(c =>
        login(n => ({ kind: 'ok', ms: n === nodeA ? c.a : c.b }), options, () => c.order)));
      for (const r of batch) { times.push(r.ms); requests.push(r.requests); }
    }
    const average = requests.reduce((sum, x) => sum + x, 0) / requests.length;
    console.log(`${label} | ${mode} | p50=${Math.round(percentile(times, 0.5))}ms | ` +
      `p99=${Math.round(percentile(times, 0.99))}ms | 平均の上流リクエスト数 ${average.toFixed(3)}本`);
  }
}
