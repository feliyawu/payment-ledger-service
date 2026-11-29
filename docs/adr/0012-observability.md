# 12. Observability: Prometheus metrics and OpenTelemetry traces

- Status: Accepted
- Date: 2026-11-29

## Context

A ledger fails quietly: a stuck outbox, a drifting cache or clients retrying in a loop do not
crash anything. We need numbers that show these states, and traces to follow one slow request
through the database, Redis and Kafka.

## Decision

- **Metrics: Micrometer → Prometheus** at `/actuator/prometheus`. Every metric is tagged
  `application=payment-ledger-service`. `http.server.requests` publishes histogram buckets so
  Prometheus can compute p95/p99 latency per endpoint and status.
- **Business metrics**, chosen because each maps to an alert:

  | Metric | Alert when |
  |---|---|
  | `ledger_outbox_pending` (gauge) | keeps growing: Kafka down or publisher stuck |
  | `ledger_outbox_publish_failures_total` | rate > 0 for minutes |
  | `ledger_reconciliation_mismatches` (gauge, last run) | > 0: cache drifted from the ledger |
  | `ledger_idempotency_replays_total{endpoint}` | sudden rise: clients timing out and retrying |

  Plus `ledger_outbox_published_total` and `ledger_reconciliation_runs_total`.
- **Traces: Micrometer Tracing with the OpenTelemetry bridge**, exported over OTLP/HTTP
  (`OTEL_EXPORTER_OTLP_ENDPOINT`). Sampling defaults to 0 (`TRACING_SAMPLING_PROBABILITY`) so
  nothing is exported without a collector; trace and span ids still appear in every log line.
- **Local stack**: `docker compose --profile observability up` adds Prometheus (`:9090`) and Jaeger
  (`:16686`). They are a profile so the default `docker compose up` stays light.

## Consequences

- The outbox gauge runs a `COUNT(*)` per scrape; cheap thanks to the partial index (ADR 0010).
- A trace for a transfer ends at the outbox insert; the Kafka publish is a separate trace started
  by the poller. Linking them would mean storing the `traceparent` in the outbox row (future work).
- No dashboards or alert rules are committed yet; the table above is the starting point.
