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

## Later changes

- **SLOs and runbook** (`docs/slo.md`, `docs/runbook.md`): four objectives built on these metrics.
  An exact 300 ms histogram bucket (`management.metrics.distribution.slo`) makes the latency
  objective a count instead of an estimate between buckets.
- **Alert rules** (`observability/alerts.yml`), one per objective plus dead letters, each linking to
  its runbook section. Errors use a burn-rate alert (14.4× the budget over 1 h and 5 min) instead of
  a fixed threshold, so a short blip does not page but a real outage does within minutes. No
  Alertmanager: firing alerts show in Prometheus and on the dashboard.
- **Alert unit tests** (`observability/alerts.test.yml`) run in CI with `promtool test rules`,
  together with `promtool check config` and a JSON check of the dashboards. Writing them caught a
  false positive: `ReconciliationNotRunning` fired on a freshly started Prometheus that had not seen
  last night's run, so it now also requires 25 hours of history.
- **Grafana** in the `observability` profile, with its datasources and the "Payment Ledger"
  dashboard provisioned from `observability/grafana`. Dashboards live in git as JSON: reviewable and
  identical on every machine, at the cost of verbose files. Edits in the UI are not saved back.
- **Replay metric labels use the route template.** `ledger_idempotency_replays_total{endpoint}`
  used the concrete path, so every refund or capture (`POST /transfers/42/reversal`) created a new
  time series. The label now comes from Spring's matched pattern (`POST /transfers/{entryId}/reversal`).
  The idempotency fingerprint keeps the concrete path on purpose: one key must not replay the
  reversal of entry 42 for a request about entry 43.
- **JDBC spans.** Traces had one span per request or job, so a slow transfer did not say whether
  the time went into waiting for a pool connection, a lock, or an insert. `datasource-micrometer`
  (1.5.x for Spring Boot 3.5) wraps the `DataSource` and records a `connection` span (from
  asking Hikari for a connection until returning it; its `acquired` event marks the end of the pool
  wait, and `commit` the commit) and a `query` span per statement, as children of the request or job span,
  through the same Micrometer Observation API as the HTTP spans. Chosen over the OpenTelemetry Java
  agent, which would also instrument JDBC but adds a `-javaagent` and a second tracing setup next
  to Micrometer. Result-set spans are off (noise). **SQL parameter values are never recorded**
  (`include-parameter-values: false`): statements appear with `?`, so account ids and amounts do
  not reach the tracing backend; `JdbcTracingIT` fails if a parameter attribute or the transferred
  amount shows up in any span. Sampling is unchanged (0 by default). With sampling 1.0 the outbox
  poller (every 500 ms) now shows its queries too, which makes Jaeger busier; production sampling
  is low, so this is accepted for now.
