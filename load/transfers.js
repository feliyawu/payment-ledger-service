// k6 load test for the ledger. See load/README.md for how to run it.
//
// Three scenarios (four with STORM_RATE), then a consistency check:
//   spread      - transfers between many accounts: the normal case, little lock contention
//   hotAccount  - every transfer leaves ONE account: worst case for row locks (ADR 0005)
//   replays     - same Idempotency-Key sent twice: the second must be a replay (ADR 0008)
//   retryStorm  - optional: STORM_SIZE copies of one request sent at once, like a client that
//                 timed out and retries in a burst; money must move once (ADR 0008, ADR 0021)
//   teardown    - runs a reconciliation and fails the test if any balance drifted (ADR 0009)

import http from 'k6/http';
import { check, fail, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const CUSTOMERS = Number(__ENV.CUSTOMERS || 50);
const DURATION = __ENV.DURATION || '1m';
// Transfers per second out of the hot account. Raise it (e.g. 100, 200) to find where the row
// lock starts to queue: p99 grows much faster than p50 once requests wait for each other.
const HOT_RATE = Number(__ENV.HOT_RATE || 20);
// Retry storm (off by default, so plain runs stay comparable with the recorded results):
// STORM_RATE bursts per second, each STORM_SIZE identical requests sharing one Idempotency-Key.
const STORM_RATE = Number(__ENV.STORM_RATE || 0);
const STORM_SIZE = Number(__ENV.STORM_SIZE || 10);
// An ADMIN key (ADR 0020): setup creates SYSTEM accounts and teardown runs a reconciliation.
const API_KEY = __ENV.API_KEY || fail('Set API_KEY, e.g. -e API_KEY=$LEDGER_ADMIN_API_KEY');

// Anything other than 201 (done) or 422 (insufficient funds, a valid business answer).
const unexpected = new Counter('unexpected_responses');

const scenarios = {
  spread: {
    executor: 'constant-arrival-rate',
    exec: 'spreadTransfers',
    rate: 50, timeUnit: '1s', duration: DURATION,
    preAllocatedVUs: 20, maxVUs: 100,
  },
  hotAccount: {
    executor: 'constant-arrival-rate',
    exec: 'hotAccountTransfers',
    rate: HOT_RATE, timeUnit: '1s', duration: DURATION,
    // Enough VUs to keep the rate when requests queue; otherwise k6 drops iterations
    // (dropped_iterations) and the queueing would not show in the latencies.
    preAllocatedVUs: 10, maxVUs: Math.max(50, HOT_RATE),
  },
  replays: {
    executor: 'constant-arrival-rate',
    exec: 'replayedTransfer',
    rate: 5, timeUnit: '1s', duration: DURATION,
    preAllocatedVUs: 5, maxVUs: 20,
  },
};

if (STORM_RATE > 0) {
  scenarios.retryStorm = {
    executor: 'constant-arrival-rate',
    exec: 'retryStorm',
    rate: STORM_RATE, timeUnit: '1s', duration: DURATION,
    preAllocatedVUs: 5, maxVUs: Math.max(20, STORM_RATE * 4),
  };
}

export const options = {
  scenarios,
  // http.batch sends at most 6 requests per host at once by default, which would turn a storm of
  // STORM_SIZE copies into a polite queue of 6. Let a whole burst go out together.
  batch: Math.max(20, STORM_SIZE),
  batchPerHost: Math.max(6, STORM_SIZE),
  thresholds: {
    'http_req_duration{scenario:spread}': ['p(95)<300'],
    // Serialized on one row lock, so slower by design; the point is that it stays correct.
    'http_req_duration{scenario:hotAccount}': ['p(95)<1000'],
    unexpected_responses: ['count==0'],
    checks: ['rate>0.99'],
  },
};

function post(path, body, key) {
  return http.post(`${BASE_URL}${path}`, JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key || uuidv4(), 'X-API-Key': API_KEY },
    tags: { name: path },
  });
}

function createAccount(type) {
  const res = post('/accounts', { name: `k6-${type}`, type, currency: 'IDR' });
  if (res.status !== 201) fail(`create account: ${res.status} ${res.body}`);
  return res.json('id');
}

function transfer(from, to, amount, key) {
  const res = post('/transfers', { fromAccountId: from, toAccountId: to, amount }, key);
  if (res.status !== 201 && res.status !== 422) unexpected.add(1);
  return res;
}

function randomInt(max) {
  return Math.floor(Math.random() * max);
}

export function setup() {
  const funding = createAccount('SYSTEM');
  const customers = [];
  for (let i = 0; i < CUSTOMERS; i++) {
    const id = createAccount('CUSTOMER');
    transfer(funding, id, 1_000_000);
    customers.push(id);
  }
  const hot = createAccount('CUSTOMER');
  transfer(funding, hot, 100_000_000);
  return { customers, hot };
}

export function spreadTransfers(data) {
  const from = data.customers[randomInt(data.customers.length)];
  let to = data.customers[randomInt(data.customers.length)];
  if (to === from) to = data.hot;
  const res = transfer(from, to, 1 + randomInt(100));
  check(res, { 'transfer answered 201/422': (r) => r.status === 201 || r.status === 422 });
}

export function hotAccountTransfers(data) {
  const to = data.customers[randomInt(data.customers.length)];
  const res = transfer(data.hot, to, 1 + randomInt(100));
  check(res, { 'hot transfer 201': (r) => r.status === 201 });
}

export function replayedTransfer(data) {
  const key = uuidv4();
  const from = data.customers[0];
  const to = data.customers[1];
  const first = transfer(from, to, 1, key);
  const second = transfer(from, to, 1, key);
  check(second, {
    'retry is a replay': (r) => r.headers['Idempotent-Replayed'] === 'true',
    'retry has same body': (r) => r.body === first.body,
  });
}

// STORM_SIZE copies of one transfer, same Idempotency-Key, sent in parallel. One copy runs the
// transfer. A copy that arrives while it is still running gets 409 + Retry-After at once instead of
// waiting on a database connection (ADR 0021); a copy that arrives after it committed is a replay.
// Then the client does what Retry-After asks: one more try, which must replay the original.
export function retryStorm(data) {
  const key = uuidv4();
  const from = data.customers[randomInt(data.customers.length)];
  let to = data.customers[randomInt(data.customers.length)];
  if (to === from) to = data.hot;
  const request = {
    method: 'POST',
    url: `${BASE_URL}/transfers`,
    body: JSON.stringify({ fromAccountId: from, toAccountId: to, amount: 1 }),
    params: {
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key, 'X-API-Key': API_KEY },
      tags: { name: '/transfers' },
    },
  };
  const responses = http.batch(Array(STORM_SIZE).fill(request));

  const inProgress = responses.filter((r) => r.status === 409 && r.headers['Retry-After'] !== undefined);
  const created = responses.filter((r) => r.status === 201);
  responses.forEach((r) => { if (r.status !== 201 && !inProgress.includes(r)) unexpected.add(1); });
  const originals = created.filter((r) => r.headers['Idempotent-Replayed'] !== 'true');
  const entryIds = new Set(created.map((r) => r.json('journalEntryId')));
  check(responses, {
    'storm: every copy answered 201 or 409 in progress': (rs) => created.length + inProgress.length === rs.length,
    'storm: exactly one original': () => originals.length === 1,
    'storm: money moved once (one journal entry)': () => entryIds.size === 1,
  });

  if (inProgress.length > 0) {
    sleep(Number(inProgress[0].headers['Retry-After']));
    const retry = http.post(request.url, request.body, request.params);
    if (retry.status !== 201) unexpected.add(1);
    check(retry, {
      'storm: retry after Retry-After replays the original': (r) => r.status === 201
        && r.headers['Idempotent-Replayed'] === 'true' && entryIds.has(r.json('journalEntryId')),
    });
  }
}

export function teardown() {
  const res = post('/reconciliations', {});
  check(res, { 'reconciliation ran': (r) => r.status === 201 });
  if (res.status === 201 && res.json('mismatchCount') !== 0) {
    fail(`ledger drifted under load: ${res.body}`);
  }
}
