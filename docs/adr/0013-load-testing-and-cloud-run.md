# 13. Load testing with k6, and Cloud Run as the deploy target

- Status: Accepted (deploy prepared, not executed)
- Date: 2026-11-29

## Context

Concurrency tests (ADR 0005, 0008) prove correctness with dozens of parallel requests. They do not
show latency under sustained load, or what one hot account costs. The project also needs a
documented path to production.

## Decision

**Load testing (k6, `load/transfers.js`)**
- Three scenarios: spread traffic, one hot account, and idempotent retries.
- Thresholds: p95 < 300 ms (spread), p95 < 1 s (hot account), zero responses other than 201/422.
- The teardown runs a reconciliation and fails the test on any mismatch, so the load test also
  proves that no balance drifted under load.
- Not in CI: results depend on the machine, and CI runners are noisy. Run it manually.

**Deploy target: Cloud Run** (`deploy/cloudrun/`)
- Container from the existing Dockerfile; Cloud SQL for PostgreSQL via a Cloud SQL Auth Proxy
  sidecar; Memorystore for Redis; a managed Kafka; secrets from Secret Manager.
- `minScale: 1` and CPU always allocated, because the outbox poller and the reconciliation job run
  outside HTTP requests. Reconciliation is triggered by Cloud Scheduler (`LEDGER_RECONCILIATION_CRON=-`).
- Alternatives: GKE gives more control but much more to operate; a single VM is cheapest but has
  no autoscaling or managed rollouts.

## Consequences

- Nothing is deployed yet; executing the guide creates billable resources.
- Always-on CPU and one warm instance cost money even when idle; the trade-off for in-process
  background work. Moving the poller to a Cloud Run Job would allow scale-to-zero.
