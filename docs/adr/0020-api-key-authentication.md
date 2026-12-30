# 20. API key authentication, account ownership and per-client idempotency keys

- Status: Accepted
- Date: 2026-12-09

## Context

Until now anyone who could reach the API could read every account and move money out of any of
them. Idempotency keys were global, so two callers who happened to pick the same key would collide
(ADR 0008 listed this as open). A payment API needs to know **who** is calling and to limit each
caller to **their own** money.

## Decision

- **API keys** in an `X-API-Key` header, checked by a small Spring Security filter
  (`ApiKeyAuthenticationFilter`). Keys look like `lk_` + 32 random bytes (Base64url). The prefix
  lets secret scanners spot a leaked key.
- **Only the SHA-256 hash is stored** (`api_clients.key_hash`, UNIQUE). Each request hashes the
  header and looks the hash up. A database leak exposes no usable keys.
- **Roles:** `CLIENT` and `ADMIN`. URL rules in `SecurityConfig`: `/admin/**` and
  `/reconciliations/**` are ADMIN-only. Public: the UI page and its assets, Swagger, health and
  metrics. Everything else needs a valid key.
- **Ownership** (`accounts.owner_client_id`) is checked in the services, because it depends on data,
  not on the URL (`AccessPolicy`):

  | Action | Allowed for |
  |---|---|
  | create account | any client, becomes the owner; SYSTEM accounts ADMIN only (they may go negative, i.e. create money) |
  | read account, balance, statement, notifications | owner |
  | transfer | owner of the **source** account (paying anyone is fine) |
  | reverse a transfer | owner of the account that **received** the money (it is theirs to give back) |
  | authorize a hold | owner of the payer account |
  | capture / void / read a hold | owner of the payer **or** the payee account |

  ADMIN may do all of it. Accounts created before this migration have no owner and are ADMIN-only.
- **Per-client idempotency:** the primary key of `idempotency_keys` becomes
  `(client_id, idempotency_key)`. The cleanup job (ADR 0016) deletes by that pair.
- **Errors:** 401 problem JSON for a missing or wrong key (written by the filter chain, which runs
  before `GlobalExceptionHandler`). 403 for a valid key that may not do this.
- **Bootstrap:** on startup the app creates an ADMIN client from `LEDGER_ADMIN_API_KEY` if it does
  not exist yet (at least 32 characters, or the app refuses to start). That admin creates further
  clients with `POST /admin/clients`.
- **The new key is returned once.** `POST /admin/clients` is a write, so it needs an
  `Idempotency-Key` like every write. But the idempotency store must never hold a usable secret.
  `IdempotentRequests` therefore stores a separate **stored view** without the key: a replay returns
  the same client with `apiKey: null`. A lost key means creating a new client.
- A new `security` package holds the filter, the filter-chain configuration, key generation and
  bootstrap, next to the layers of ADR 0007 (like `config` and `messaging`).
- **Lesson from ADR 0019 applied:** `AccessPolicy` reads owners with a scalar projection, never as
  `Account` entities, so it cannot hand `LedgerService` a stale, unlocked account.

Alternatives considered:

1. **JWT / OAuth2.** Standard for end users logging in through an identity provider. It needs a
   token issuer and key rotation. Server-to-server payment APIs (Stripe, Adyen) use API keys, which
   is this project's case.
2. **bcrypt / argon2 for the key hash.** Those are deliberately slow so that guessing *human*
   passwords is expensive. A 256-bit random key cannot be guessed at any hashing speed, and a slow
   hash would add tens of milliseconds to every request. SHA-256 also allows an indexed lookup by
   hash. bcrypt's per-row salt makes that impossible, so every request would have to try every client.
3. **Return 404 instead of 403 for other clients' accounts**, to hide which ids exist. Stricter, but
   it makes debugging harder for legitimate clients. Ids are not secret here, so 403 is used.
4. **Exempt `POST /admin/clients` from idempotency** because of the secret. That breaks a CLAUDE.md
   rule. The stored view keeps the rule and keeps secrets out of the store.

## Consequences

- Every integration test runs as a test ADMIN by default (`TestcontainersConfiguration` registers
  the key and a `RestTemplate` interceptor). `SecurityIT` runs the ownership rules with two CLIENTs.
- Local setup needs `LEDGER_ADMIN_API_KEY` in `.env` (Compose refuses to start without it). k6 needs
  `-e API_KEY=...`, and the Ledger Explorer has an API key field (kept in the browser's localStorage).
- One indexed lookup per request. No caching of keys yet. A deactivated key (`active = false`) stops
  working on the next request.
- Not done yet: ~~key rotation, deactivation through the API~~ (done in ADR 0022), ~~rate limiting
  per client~~ (done in ADR 0023), and scoping metrics (`/actuator/prometheus` stays public; restrict
  it by network in production).
