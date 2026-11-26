# Payment Ledger Service

Portfolio project: a double-entry payment ledger API. Built from scratch as a personal learning project.
No employer code, data, or internal naming may be used in this repository.

## Goals

- Show correct money movement: double-entry accounting, idempotency, safe concurrency.
- Show production habits: tests, migrations, CI, observability, documented design decisions.
- Keep scope small. Backend-first: API + Swagger. A small demo UI ("Ledger Explorer") is the last milestone only; it must not contain business logic.

## Tech stack

- Java 21, Spring Boot 3 (latest stable), Maven
- PostgreSQL + Flyway migrations
- JUnit 5, Mockito, Testcontainers (integration tests run against real PostgreSQL)
- Docker Compose for local setup (`docker compose up` must start everything)
- Later phases: Kafka (outbox pattern), Redis, OpenTelemetry/Prometheus, k6, GCP Cloud Run

## Domain rules (never break these)

- Money is stored as `BIGINT` in minor units (e.g. cents). Never use `float`/`double` for money.
- Every transfer creates one journal entry with at least two ledger lines. Sum of debits must equal sum of credits.
- Ledger lines are append-only. Never UPDATE or DELETE them. Corrections are new reversing entries.
- Balance is derived from ledger lines (a cached balance is allowed only if it is updated in the same DB transaction).
- An account balance must never go below zero unless the account type allows it.
- Every write endpoint requires an `Idempotency-Key` header. Same key + same payload returns the original result; same key + different payload returns 409.
- When locking multiple accounts, always lock in ascending account ID order to avoid deadlocks.

## Code conventions

- Package by layer: `controller`, `service`, `repository`, `model` (JPA entities, enums, domain value objects), `dto` (API request/response records), `exception` (domain exceptions + global handler), `validation`. Tests mirror these packages; `*IT` integration tests live in `integration`. See ADR 0007.
- Only `LedgerService` may write ledger lines or call `Account.applyLedgerDelta`. Package-by-layer cannot enforce this with visibility, so code review must.
- Controllers stay thin; business logic lives in services; no business logic in entities' setters.
- Use constructor injection. No field injection.
- DTOs are Java records. Validate input with Bean Validation.
- Errors return RFC 7807 problem details.

## Testing rules

- Every feature ships with tests in the same change.
- Integration tests use Testcontainers, not H2.
- Concurrency features need a test that runs many parallel requests (e.g. 100 transfers from one account) and asserts no lost updates and no negative balance.

## How to work with me (learning mode)

- I am learning. Before writing code for a new feature, propose a short plan and wait for my approval.
- You write the code, including core domain logic. Afterwards, explain the core logic (transfer, locking, idempotency) line by line; I review and ask questions.
- After each milestone, give me 3–5 interview-style practice questions about it.
- Keep each change small enough to review in one sitting. One feature per commit.
- When you choose between alternatives, explain the trade-off in 2–3 sentences.
- Record significant design decisions in `docs/adr/NNNN-title.md`.

## Commands

- Build and test: `./mvnw verify`
- Run locally: `docker compose up -d` then `./mvnw spring-boot:run`
