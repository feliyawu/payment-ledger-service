# 23. Rate limiting per API client

- Status: Accepted
- Date: 2026-12-28

## Context

Since ADR 0020 every request belongs to an API client, but nothing limits how many requests one
client sends. A client with a bug (a retry loop without backoff) or a leaked key can use up the
database connection pool and slow down every other client. ADR 0021 stopped duplicates of one
request from holding connections; it does nothing against many different requests.

The app can run as several instances (Cloud Run scales out), so a limit counted in one JVM's memory
would really be "limit × number of instances". Redis is already part of the stack (balance cache,
ADR 0008).

## Options

1. **In-memory counter per instance** (e.g. Bucket4j with a local map). No network call, but the
   real limit changes with the number of instances and resets on every restart.
2. **Token bucket in Redis** (Bucket4j's Redis backend, or a Lua script). Smooth: no burst at window
   edges. More state per client (tokens + last refill time) and a library or a longer script.
3. **Fixed one-minute window in Redis**: one key per client per minute,
   `ledger:ratelimit:{clientId}:{minute}`, counted with `INCR`. One round trip, easy to read and
   test. Weakness: a client can send the full limit at the end of one minute and again at the start
   of the next, so up to 2× the limit in a short time.
4. **At the edge** (API gateway, Cloud Armor). The right place in a big system, but outside this
   repository and not runnable with `docker compose up`.

## Decision

Option 3, in a servlet filter that runs right after `ApiKeyAuthenticationFilter`.

- `INCR` and `EXPIRE` run in **one Lua script**, so they are atomic: two parallel requests can never
  get the same count, and a key never stays without an expiry if the app dies between the two
  commands. `RateLimitIT` sends 20 parallel requests with a limit of 5 and gets exactly 5 through.
- Default **600 requests per minute per client** (`RATE_LIMIT_PER_MINUTE`),
  `ledger.rate-limit.enabled` turns it off.
- Every limited response carries `RateLimit-Limit`, `RateLimit-Remaining` and `RateLimit-Reset`
  (seconds until the window ends). Over the limit: **429** problem details with `Retry-After`, and
  the request never reaches a controller, so a rejected `POST` changes nothing and stores no
  idempotency key. A 429 is safe to retry with the same `Idempotency-Key`.
- Only **CLIENT** keys are limited. ADMIN keys are not: operators and the k6 load test use them,
  and an admin must be able to deactivate a misbehaving client (ADR 0022) while it floods the API.
- Requests without a valid key are not counted: they are rejected with 401 before the filter and
  cost one indexed lookup.
- **Fail open:** if Redis is down or slow (500 ms timeout), the request is allowed and
  `ledger_rate_limit_unavailable_total` goes up. The limit protects the database; refusing all
  payments because the protection is broken would be worse than running without it for a while.
  Rejections are counted in `ledger_rate_limit_rejected_total`.

## Consequences

- One extra Redis round trip per CLIENT request (well under a millisecond locally).
- The limit holds across any number of app instances.
- Bursts up to 2× the limit are possible across a minute boundary. Acceptable for protecting the
  pool; switch to a token bucket (option 2) if a smooth rate is ever needed.
- While Redis is down there is no limit. The metric makes that visible.
- Not done: different limits per client or per endpoint, and a separate (lower) limit for writes.
