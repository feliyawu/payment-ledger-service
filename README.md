# Payment Ledger Service

A double-entry payment ledger API built as a personal learning and portfolio project.
It focuses on correct money movement: double-entry accounting, idempotent writes, and safe concurrency.

> Status: All milestones done (accounts, double-entry ledger, transfers with safe concurrency, idempotency keys, reconciliation, transactional outbox to Kafka, Redis balance cache, observability, k6 load tests, Ledger Explorer demo UI, transfer reversals, idempotency key expiry, idempotent Kafka consumer, account statements, holds, API key auth; Cloud Run deploy prepared).

## Tech stack

- Java 21, Spring Boot 3.5, Maven (wrapper included)
- PostgreSQL 16, Flyway migrations
- JUnit 5, Mockito, Testcontainers
- Docker Compose, GitHub Actions
- Planned: Kafka (outbox pattern), Redis, OpenTelemetry/Prometheus, k6, GCP Cloud Run

## Run locally

Prerequisites: JDK 21 and Docker. (The Maven build downloads its own Node for the UI;
add `-Dskip.installnodenpm -Dskip.npm` to skip the UI. UI hot reload: `cd ui && npm install && npm run dev`.)

Everything in Docker (PostgreSQL, Kafka, Redis and the app):

```bash
cp .env.example .env          # then set DB_PASSWORD and LEDGER_ADMIN_API_KEY
docker compose up -d --build
```

Fast edit-run loop (infrastructure in Docker, app on your machine):

```bash
docker compose up -d postgres kafka redis
./mvnw spring-boot:run        # Windows PowerShell: .\mvnw.cmd spring-boot:run
```

- Ledger Explorer (demo UI): http://localhost:8080/
- Health: http://localhost:8080/actuator/health
- Metrics (Prometheus format): http://localhost:8080/actuator/prometheus
- Optional Prometheus + Jaeger: `TRACING_SAMPLING_PROBABILITY=1.0 docker compose --profile observability up -d --build`,
  then http://localhost:9090 (metrics) and http://localhost:16686 (traces). See ADR 0012.
- Swagger UI: http://localhost:8080/swagger-ui.html (click **Authorize** and paste an API key)

### API keys (ADR 0020)

Every API call needs an `X-API-Key` header. On startup the app creates an ADMIN client from
`LEDGER_ADMIN_API_KEY` in `.env`. Use it to create keys for other clients:

```bash
curl -s -X POST http://localhost:8080/admin/clients \
  -H "X-API-Key: $LEDGER_ADMIN_API_KEY" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"name":"shop","role":"CLIENT"}'
# -> {"id":2,"name":"shop","role":"CLIENT",...,"apiKey":"lk_..."}   (shown once; store it)
```

A CLIENT sees and spends only its own accounts and can create only CUSTOMER accounts. ADMIN can
do everything, including SYSTEM accounts and reconciliation.

## Run tests

```bash
./mvnw verify
```

Load tests (k6, checks latency *and* that no balance drifted): see [`load/README.md`](load/README.md).
Deploying to Cloud Run: see [`deploy/cloudrun/README.md`](deploy/cloudrun/README.md).

Integration tests (`*IT`) start a real PostgreSQL in Docker via Testcontainers, so Docker must be running.

## Troubleshooting

- **`password authentication failed for user "ledger"`**: another PostgreSQL (e.g. a native install)
  already listens on port 5432, so the app connects to it instead of the container.
  Set `DB_PORT` to a free port in `.env` (e.g. `5440`), then `docker compose up -d` again.
- **Port 8080 already in use**: set `SERVER_PORT=8081` in `.env`.

## Design decisions

Architecture Decision Records live in [`docs/adr/`](docs/adr/). Start with
[0005 locking](docs/adr/0005-pessimistic-locking-in-id-order.md) and
[0008 idempotency](docs/adr/0008-idempotency-keys.md).

## Roadmap

| # | Milestone | Status |
|---|---|---|
| 1 | Project skeleton: Maven, Docker Compose, Flyway, CI, Testcontainers | Done |
| 2 | Accounts: create/fetch, RFC 7807 errors | Done |
| 3 | Double-entry ledger: journal entries, append-only ledger lines | Done |
| 4 | Transfers: pessimistic locking in ascending id order, no negative balances | Done |
| 5 | Idempotency keys: replay same request, 409 on payload mismatch | Done |
| 6 | Parallel reconciliation job | Done |
| 7 | Transactional outbox + Kafka | Done |
| 8 | Redis balance cache (read-only, evicted after commit) | Done |
| 9 | Observability: Prometheus, OpenTelemetry | Done |
| 10 | k6 load tests + Cloud Run deploy (prepared, not deployed) | Done |
| 11 | Ledger Explorer: small demo UI (React + Vite), served by Spring Boot | Done |
| 12 | Transfer reversal: `POST /transfers/{id}/reversal`, a new reversing entry, at most once per transfer | Done |
| 13 | Idempotency key expiry: hourly batched cleanup after a 24 h retention window | Done |
| 14 | Kafka consumer: idempotent account notifications (dedup table, DLT), `GET /accounts/{id}/notifications` | Done |
| 15 | Account statement: running `balance_after` per line, cursor pagination, `balance?asOf=` | Done |
| 16 | Holds: authorize → capture (partial) / void, expiry job, per-payer HOLD account | Done |
| 17 | API key auth: hashed keys, CLIENT/ADMIN, account ownership, per-client idempotency keys | Done |
