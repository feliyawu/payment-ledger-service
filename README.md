# Payment Ledger Service

[![CI](https://github.com/feliyawu/payment-ledger-service/actions/workflows/ci.yml/badge.svg)](https://github.com/feliyawu/payment-ledger-service/actions/workflows/ci.yml)

A double-entry payment ledger API, built from scratch as a personal learning and portfolio project.
It focuses on moving money **correctly**: every transfer balances, nothing is ever edited, retries
never pay twice, and parallel requests never overspend.

**Stack:** Java 21 · Spring Boot 3.5 · PostgreSQL 16 + Flyway · Kafka · Redis · Testcontainers ·
Prometheus + OpenTelemetry · k6 · Docker Compose · GitHub Actions · React (demo UI)

## Screenshots

![Ledger Explorer demo UI](docs/images/ledger-explorer.png)

*Ledger Explorer (the demo UI at `/`): an account with its derived balance, and a transfer answered with HTTP 201.*

![Payment Ledger Grafana dashboard](docs/images/grafana-dashboard.png)

*The provisioned "Payment Ledger" Grafana dashboard during a k6 run: SLOs, transfer rate and p50/p95/p99 latency.*

![k6 load test summary](docs/images/k6-results.png)

*A 30-second k6 run of [load/transfers.js](load/transfers.js): every check and threshold passes, p99 under 15 ms.*

## Highlights

| Topic | What it does | Read more |
|---|---|---|
| **Double-entry, enforced by the database** | Every journal entry sums to zero, and ledger lines are append-only. PostgreSQL triggers reject unbalanced, updated or deleted lines, whatever the client does. | [ADR 0003](docs/adr/0003-ledger-line-amount-model.md), [0004](docs/adr/0004-ledger-integrity-in-database.md) |
| **Safe concurrency** | Pessimistic row locks (`SELECT ... FOR UPDATE`) taken in ascending account id order, so there are no lost updates and no deadlocks. A test runs 100 parallel transfers from one account and checks that nothing is overspent. | [ADR 0005](docs/adr/0005-pessimistic-locking-in-id-order.md), [`TransferConcurrencyIT`](src/test/java/io/ledger/integration/TransferConcurrencyIT.java) |
| **Idempotent writes** | Every write needs an `Idempotency-Key`. The key is claimed in the same transaction as the write, so a retry replays the original response and never moves money twice. A duplicate that arrives while the original is still running gets `409` + `Retry-After` at once instead of holding a database connection. Keys are scoped per client and expire after 24 h. | [ADR 0008](docs/adr/0008-idempotency-keys.md), [0016](docs/adr/0016-idempotency-key-expiry.md), [0021](docs/adr/0021-in-flight-idempotent-duplicates.md), [`IdempotencyApiIT`](src/test/java/io/ledger/integration/IdempotencyApiIT.java) |
| **Events without dual writes** | A transactional outbox publishes ledger events to Kafka. An idempotent consumer, with a dead-letter topic, builds account notifications exactly once per event. | [ADR 0010](docs/adr/0010-transactional-outbox-kafka.md), [0017](docs/adr/0017-idempotent-kafka-consumer.md) |
| **Refunds and holds** | Refunds are new reversing entries (at most one per transfer). Holds (authorize → capture / void / expire) move money into a per-payer HOLD account, so balances always show what can be spent. | [ADR 0015](docs/adr/0015-transfer-reversal.md), [0019](docs/adr/0019-holds.md) |
| **A real bug, caught by tests** | An early version of holds loaded accounts before locking them. Hibernate then returned the stale, already-loaded object even though the row was locked, and parallel transfers overspent. The concurrency test and the reconciliation job caught it. | [ADR 0019](docs/adr/0019-holds.md) ("Lesson from building this") |
| **Statements** | Each ledger line stores the balance after it, computed under the lock. Statements use cursor (keyset) pagination, and `balance?asOf=` returns a past balance with one index lookup. | [ADR 0018](docs/adr/0018-account-statement.md) |
| **Production habits** | Flyway migrations, integration tests against real PostgreSQL and Kafka, CI, nightly reconciliation, Prometheus metrics, OpenTelemetry traces down to each SQL query, k6 load tests with recorded results, SLOs with an error budget, a runbook, and a prepared Cloud Run deployment. | [ADR 0009](docs/adr/0009-parallel-reconciliation.md), [0012](docs/adr/0012-observability.md), [0013](docs/adr/0013-load-testing-and-cloud-run.md), [SLOs](docs/slo.md), [runbook](docs/runbook.md), [k6 results](load/README.md#results-2026-12-16) |

## Architecture

```mermaid
flowchart LR
    client[API client / Ledger Explorer UI] -->|X-API-Key + Idempotency-Key| api

    subgraph app [Spring Boot app]
        api[Controllers] --> services[Services]
        services --> ledger[LedgerService<br/>locks, balances, ledger lines]
        publisher[Outbox publisher]
        consumer[Notification consumer]
        jobs[Scheduled jobs<br/>reconciliation, hold expiry, key cleanup]
    end

    ledger --> pg[(PostgreSQL<br/>accounts, journal entries,<br/>ledger lines, outbox)]
    services -.->|read-through cache| redis[(Redis)]
    publisher -->|poll outbox| pg
    publisher --> kafka[[Kafka: ledger.events]]
    kafka --> consumer
    consumer -->|notifications, processed_events| pg
    jobs --> pg
```

Only `LedgerService` writes ledger lines and changes balances. Everything else (transfers, refunds,
holds) builds a list of posting lines and asks it to post them. Code is organized by layer
(`controller`, `service`, `repository`, `model`, `dto`, ...), see [ADR 0007](docs/adr/0007-package-by-layer.md).

## API

All endpoints need an `X-API-Key` header. Every `POST` also needs an `Idempotency-Key` header.
Errors are RFC 7807 problem details. The full reference is in Swagger UI.
Same key + same request returns the original response (`Idempotent-Replayed: true`); while the
original is still running it returns `409` with `Retry-After`, so retry the same request later.
Same key + a different request returns `409` and must not be retried.
CLIENT keys are limited to 600 requests per minute (`RATE_LIMIT_PER_MINUTE`); responses carry
`RateLimit-Limit`, `RateLimit-Remaining` and `RateLimit-Reset`, and over the limit you get `429`
with `Retry-After` ([ADR 0023](docs/adr/0023-rate-limiting-per-client.md)).

| Endpoint | Purpose |
|---|---|
| `POST /accounts`, `GET /accounts/{id}` | Create or read an account (`CUSTOMER`, or `SYSTEM` for admins) |
| `GET /accounts/{id}/balance[?asOf=]` | Current balance, or the balance at a point in time |
| `GET /accounts/{id}/statement?limit=&cursor=` | Ledger lines with running balance, newest first |
| `GET /accounts/{id}/notifications` | Notifications built by the Kafka consumer |
| `POST /transfers` | Move money between two accounts |
| `POST /transfers/{entryId}/reversal` | Refund a transfer with a reversing entry |
| `POST /holds`, `POST /holds/{id}/capture`, `POST /holds/{id}/void`, `GET /holds/{id}` | Reserve money, then take it (fully or partly) or release it |
| `POST /reconciliations`, `GET /reconciliations/{id}` | Compare cached balances with the ledger (admin) |
| `POST /admin/clients`, `GET /admin/clients[/{id}]` | Create an API client and its key, or list clients (admin) |
| `POST /admin/clients/{id}/key-rotation`, `/deactivation`, `/activation` | Rotate a key with a grace period, or lock a client out (admin) |

## Run locally

Prerequisites: JDK 21 and Docker.

```bash
cp .env.example .env          # set DB_PASSWORD and LEDGER_ADMIN_API_KEY (at least 32 characters)
docker compose up -d --build  # PostgreSQL, Kafka, Redis and the app
```

| What | Where |
|---|---|
| Swagger UI (click **Authorize**, paste `LEDGER_ADMIN_API_KEY`) | http://localhost:8080/swagger-ui.html |
| Ledger Explorer demo UI | http://localhost:8080/ |
| Health / Prometheus metrics | http://localhost:8080/actuator/health, http://localhost:8080/actuator/prometheus |

Fast edit-run loop, with the infrastructure in Docker and the app on your machine:

```bash
docker compose up -d postgres kafka redis
./mvnw spring-boot:run        # Windows PowerShell: .\mvnw.cmd spring-boot:run
```

More options:

- **Prometheus, Grafana, Jaeger:** `TRACING_SAMPLING_PROBABILITY=1.0 docker compose --profile observability up -d --build`,
  then http://localhost:3000 (Grafana dashboard "Payment Ledger"), http://localhost:9090 (metrics, and
  alerts under `/alerts`) and http://localhost:16686 (traces). Port 3000 taken? Set `GRAFANA_PORT=3001`.
  See [ADR 0012](docs/adr/0012-observability.md), [SLOs](docs/slo.md) and [runbook](docs/runbook.md).
- **UI:** the Maven build downloads its own Node. Add `-Dskip.installnodenpm -Dskip.npm` to skip it.
  For UI hot reload: `cd ui && npm install && npm run dev`.

### API keys

On the first start the app creates an ADMIN client from `LEDGER_ADMIN_API_KEY`. Use it to create keys for
other clients:

```bash
curl -s -X POST http://localhost:8080/admin/clients \
  -H "X-API-Key: $LEDGER_ADMIN_API_KEY" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"name":"shop","role":"CLIENT"}'
# -> {"id":2,"name":"shop","role":"CLIENT",...,"apiKey":"lk_..."}   (shown once; store it)
```

A CLIENT sees and spends only its own accounts and can create only CUSTOMER accounts. ADMIN can do
everything, including SYSTEM accounts and reconciliation. Only a SHA-256 hash of each key is
stored. See [ADR 0020](docs/adr/0020-api-key-authentication.md).

Rotate a key without downtime: the new key works at once, the old one for the grace period
(default 24 h; `PT0S` revokes it immediately, e.g. after a leak):

```bash
curl -s -X POST http://localhost:8080/admin/clients/2/key-rotation \
  -H "X-API-Key: $LEDGER_ADMIN_API_KEY" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"previousKeyValidFor":"PT24H"}'
# -> {..., "previousKeyValidUntil":"...", "apiKey":"lk_..."}   (new key, shown once)
```

`POST /admin/clients/{id}/deactivation` locks a client out on its next request. The last active
admin cannot be deactivated. `LEDGER_ADMIN_API_KEY` only creates an admin while none is active
(first start, or recovery), so rotating the bootstrap key through the API sticks. See
[ADR 0022](docs/adr/0022-api-key-rotation.md).

## Tests

```bash
./mvnw verify
```

Integration tests (`*IT`) run against real PostgreSQL and Kafka in Docker through Testcontainers, so
Docker must be running.

- Load tests (k6, checks latency *and* that no balance drifted): [`load/README.md`](load/README.md)
- Deploying to Cloud Run (prepared, not deployed): [`deploy/cloudrun/README.md`](deploy/cloudrun/README.md)

## Troubleshooting

- **`password authentication failed for user "ledger"`**: another PostgreSQL (e.g. a native install)
  already listens on port 5432, so the app connects to it instead of the container.
  Set `DB_PORT` to a free port in `.env` (e.g. `5440`), then `docker compose up -d` again.
- **`required variable LEDGER_ADMIN_API_KEY is missing`**: add it to `.env`, for example
  `echo "LEDGER_ADMIN_API_KEY=$(openssl rand -base64 32)" >> .env`.
- **Every request returns 401**: send the `X-API-Key` header (in Swagger UI: **Authorize**).
- **Port 8080 already in use**: set `SERVER_PORT=8081` in `.env`.

## Design decisions

| ADR | Decision |
|---|---|
| [0001](docs/adr/0001-money-as-minor-units.md) | Store money as `BIGINT` minor units |
| [0002](docs/adr/0002-account-id-strategy.md) | Database-generated `BIGINT` account ids |
| [0003](docs/adr/0003-ledger-line-amount-model.md) | Signed amounts on ledger lines |
| [0004](docs/adr/0004-ledger-integrity-in-database.md) | Ledger integrity enforced in the database |
| [0005](docs/adr/0005-pessimistic-locking-in-id-order.md) | Pessimistic row locks in ascending account id order |
| [0006](docs/adr/0006-cached-balance.md) | Cached balance column, updated in the posting transaction |
| [0007](docs/adr/0007-package-by-layer.md) | Package by layer |
| [0008](docs/adr/0008-idempotency-keys.md) | Idempotency keys claimed in the same transaction as the write |
| [0009](docs/adr/0009-parallel-reconciliation.md) | Parallel reconciliation of cached balances |
| [0010](docs/adr/0010-transactional-outbox-kafka.md) | Transactional outbox to Kafka |
| [0011](docs/adr/0011-redis-balance-read-cache.md) | Redis as a read-only balance cache |
| [0012](docs/adr/0012-observability.md) | Prometheus metrics and OpenTelemetry traces |
| [0013](docs/adr/0013-load-testing-and-cloud-run.md) | k6 load tests, Cloud Run as the deploy target |
| [0014](docs/adr/0014-ledger-explorer-ui.md) | Ledger Explorer demo UI served by Spring Boot |
| [0015](docs/adr/0015-transfer-reversal.md) | Refunds as reversing entries |
| [0016](docs/adr/0016-idempotency-key-expiry.md) | Idempotency keys expire after 24 h |
| [0017](docs/adr/0017-idempotent-kafka-consumer.md) | Idempotent Kafka consumer with a dead-letter topic |
| [0018](docs/adr/0018-account-statement.md) | Stored running balance and cursor pagination |
| [0019](docs/adr/0019-holds.md) | Holds as movements into a per-payer HOLD account |
| [0020](docs/adr/0020-api-key-authentication.md) | API keys, account ownership, per-client idempotency |
| [0021](docs/adr/0021-in-flight-idempotent-duplicates.md) | Duplicates of an in-flight request get 409 + Retry-After, not a wait |
| [0022](docs/adr/0022-api-key-rotation.md) | API key rotation with a grace period; client deactivation |
| [0023](docs/adr/0023-rate-limiting-per-client.md) | Rate limit per CLIENT key: Redis fixed window, fails open |

## Roadmap

All milestones are done. The Cloud Run deployment is prepared but deliberately not deployed.

| # | Milestone |
|---|---|
| 1 | Project skeleton: Maven, Docker Compose, Flyway, CI, Testcontainers |
| 2 | Accounts: create/fetch, RFC 7807 errors |
| 3 | Double-entry ledger: journal entries, append-only ledger lines |
| 4 | Transfers: pessimistic locking in ascending id order, no negative balances |
| 5 | Idempotency keys: replay same request, 409 on payload mismatch |
| 6 | Parallel reconciliation job |
| 7 | Transactional outbox + Kafka |
| 8 | Redis balance cache (read-only, evicted after commit) |
| 9 | Observability: Prometheus, OpenTelemetry (later: JDBC connection and query spans) |
| 10 | k6 load tests + Cloud Run deploy (prepared, not deployed) |
| 11 | Ledger Explorer: small demo UI (React + Vite), served by Spring Boot |
| 12 | Transfer reversal: a new reversing entry, at most once per transfer |
| 13 | Idempotency key expiry: hourly batched cleanup after 24 h |
| 14 | Kafka consumer: idempotent account notifications (dedup table, DLT) |
| 15 | Account statement: running `balance_after`, cursor pagination, `balance?asOf=` |
| 16 | Holds: authorize → capture (partial) / void, expiry job, per-payer HOLD account |
| 17 | API key auth: hashed keys, CLIENT/ADMIN, account ownership, per-client idempotency keys |
| 18 | Retry storms: in-flight duplicates get 409 + `Retry-After` instead of holding a DB connection |
| 19 | API key rotation with a grace period, client deactivation, last-admin protection |
| 20 | Rate limiting per client: Redis fixed window, `429` + `Retry-After`, `RateLimit-*` headers |

## License

MIT, see [LICENSE](LICENSE).
