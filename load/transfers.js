// k6 load test for the ledger. See load/README.md for how to run it.
//
// Three scenarios, then a consistency check:
//   spread      - transfers between many accounts: the normal case, little lock contention
//   hotAccount  - every transfer leaves ONE account: worst case for row locks (ADR 0005)
//   replays     - same Idempotency-Key sent twice: the second must be a replay (ADR 0008)
//   teardown    - runs a reconciliation and fails the test if any balance drifted (ADR 0009)

import http from 'k6/http';
import { check, fail } from 'k6';
import { Counter } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const CUSTOMERS = Number(__ENV.CUSTOMERS || 50);
const DURATION = __ENV.DURATION || '1m';
// Transfers per second out of the hot account. Raise it (e.g. 100, 200) to find where the row
// lock starts to queue: p99 grows much faster than p50 once requests wait for each other.
const HOT_RATE = Number(__ENV.HOT_RATE || 20);
// An ADMIN key (ADR 0020): setup creates SYSTEM accounts and teardown runs a reconciliation.
const API_KEY = __ENV.API_KEY || fail('Set API_KEY, e.g. -e API_KEY=$LEDGER_ADMIN_API_KEY');

// Anything other than 201 (done) or 422 (insufficient funds, a valid business answer).
const unexpected = new Counter('unexpected_responses');

export const options = {
  scenarios: {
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
  },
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

export function teardown() {
  const res = post('/reconciliations', {});
  check(res, { 'reconciliation ran': (r) => r.status === 201 });
  if (res.status === 201 && res.json('mismatchCount') !== 0) {
    fail(`ledger drifted under load: ${res.body}`);
  }
}
