# 22. API key rotation with a grace period, and client deactivation

- Status: Accepted
- Date: 2026-12-28

## Context

ADR 0020 gave every client one API key, stored as a SHA-256 hash, and listed rotation and
deactivation through the API as not done. Without them a leaked key can only be stopped with SQL,
and replacing a key means downtime: the moment the new key exists the old one stops working, but
the client's servers cannot all switch at that exact moment.

There was also a trap in the bootstrap admin: on every start the app inserted an ADMIN client for
`LEDGER_ADMIN_API_KEY` unless that exact key hash existed. A bootstrap key replaced through an API
would have come back as a new admin on the next restart.

## Options

1. **A separate `api_keys` table** (many keys per client, each with its own expiry). Most general,
   but a data migration, a join on every request, and more code for a need of "old and new key for
   a while".
2. **Two key columns on `api_clients`**: `key_hash` (current) and `previous_key_hash` +
   `previous_key_expires_at`. At most two valid keys per client, which is what rotation needs.
3. **Immediate replacement only.** Simplest, but every rotation is an outage for the client.

## Decision

Option 2.

- `POST /admin/clients/{id}/key-rotation`, body optional `{"previousKeyValidFor": "PT24H"}`:
  generates a new key and returns it **once**. The current key moves to `previous_key_hash` and
  keeps working until `previous_key_expires_at`. Default 24 h, maximum 7 days, `PT0S` revokes the
  old key at once (for a leaked key). Rotating again replaces the previous key: never more than two.
- The filter accepts `key_hash = h OR (previous_key_hash = h AND previous_key_expires_at > now())`,
  only for active clients. Both columns have a UNIQUE index (the second one partial).
- An idempotent replay of a rotation returns `apiKey: null`, like creation (ADR 0020): the
  idempotency store never holds a usable key.
- `POST /admin/clients/{id}/deactivation` and `/activation`. Every key of a deactivated client stops
  working on its next request (no key cache).
- Two rules keep someone able to manage the ledger, both answered with 422:
  - an admin cannot deactivate the client whose key it is using;
  - the last active admin cannot be deactivated. To make this hold when two admins deactivate each
    other at the same moment, the service first locks every active ADMIN row (`FOR UPDATE`, in id
    order) and only then counts. Without the lock both requests saw two admins and both succeeded,
    leaving none (`ApiKeyRotationIT` fails that way with the lock removed).
- `GET /admin/clients` and `GET /admin/clients/{id}` show clients with `active` and
  `previousKeyValidUntil`; never a key.
- **Bootstrap admin:** `LEDGER_ADMIN_API_KEY` now creates an admin only when **no active admin
  exists**: on the first start, or as break-glass recovery after every admin was deactivated. While
  an admin exists the variable is ignored, so a rotated bootstrap key stays rotated.
- Rotations and (de)activations are logged with the acting client's id.

## Consequences

- A client can rotate without downtime: start sending the new key, then the old one expires.
- Changing `LEDGER_ADMIN_API_KEY` in the environment no longer adds an admin to an existing
  database. Use the rotation API for the bootstrap admin too.
- Each request still costs one indexed lookup; the OR uses both indexes (bitmap OR in PostgreSQL).
- Not done: clients rotating their own key (today an admin does it), key expiry without rotation,
  and an audit table (only log lines).
