# 8. Idempotency keys claimed in the same transaction as the write

- Status: Accepted
- Date: 2026-11-26

## Context

Clients retry writes after timeouts without knowing whether the first attempt succeeded. Without
protection a retried `POST /transfers` moves money twice. Every write endpoint already requires an
`Idempotency-Key` header; this decision is how the server uses it. Rules (CLAUDE.md): same key +
same payload returns the original result; same key + different payload returns 409.

Options for when to record the key:

1. **Insert the key at the end**, together with the response. Two concurrent duplicates both run
   the transfer; the loser fails on the unique constraint at commit and must roll back and then
   replay. Correct, but the duplicate does all the work (and takes all the account locks) for nothing,
   and the failure-then-replay path is awkward to code.
2. **Claim the key first** (`INSERT ... ON CONFLICT DO NOTHING`) in the same transaction, then run
   the write, then store the response. A concurrent duplicate's INSERT waits on the primary-key
   index until the first transaction ends, then sees the completed row and replays it. Money logic
   never runs twice.
3. **Separate "in progress" state** committed before the write (Stripe-style). Needed when the
   write spans several transactions or remote calls; here everything is one local transaction.

## Decision

- Option 2. `IdempotencyService.execute` claims the key, runs the action and stores the response,
  all in one transaction that the transfer joins.
- **Fingerprint** = SHA-256 of `"<METHOD> <path>\n" + re-serialized request JSON`. Re-serializing
  the validated record makes whitespace and field order irrelevant; including the endpoint makes a
  key reused on another endpoint a 409.
- **Failed requests are not stored.** A failing write rolls back the claim too, so the client can
  retry with the same key after fixing the cause (e.g. funding the account). Stripe instead stores
  and replays errors; that is stricter but forces a new key after every fix.
- The response is stored as **TEXT, not JSONB**: JSONB normalizes key order and whitespace, and a
  replay must be byte-identical. The `Location` header is stored too.
- Replays carry `Idempotent-Replayed: true`.

## Consequences

- At most one execution per key, proven under concurrency by `IdempotencyApiIT`.
- ~~A duplicate waits while the first request runs.~~ Superseded by ADR 0021: a duplicate of a
  request that is still running gets 409 + `Retry-After` at once, so it never holds a connection.
- ~~Keys are scoped globally, not per client.~~ Superseded by ADR 0020: keys are scoped per API client.
- ~~Keys never expire.~~ Superseded by ADR 0016: keys are deleted after a 24 h retention window.
- Write endpoints return pre-serialized JSON (`ResponseEntity<String>`); `@ApiResponse` keeps the
  response schema in Swagger.
