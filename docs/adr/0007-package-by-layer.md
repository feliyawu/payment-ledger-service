# 7. Package by layer instead of by feature

- Status: Accepted (supersedes the "package by feature" convention used in Milestones 1–4)
- Date: 2026-11-17

## Context

The code was organized by feature (`account`, `ledger`, `transfer`, `common`). The owner prefers
grouping by technical layer, which is the layout most Spring Boot tutorials and many teams use,
and which makes it easy to find "all controllers" or "all repositories" in one place. Options:

1. **Package by feature**: each feature folder holds its own controller, service, repository and
   entities. Boundaries are visible, and helpers can stay package-private. Folders stay small as
   features are added.
2. **Package by layer**: one folder per layer (`controller`, `service`, `repository`, ...).
   Familiar and predictable, but each folder grows with every feature, and anything used by another
   layer must be `public`.

## Decision

Use package by layer under `io.ledger`:

| Package | Contents |
|---|---|
| `controller` | REST controllers (thin, no business logic) |
| `service` | Business logic and transactions |
| `repository` | Spring Data JPA repositories |
| `model` | JPA entities, enums, internal value objects such as `PostingLine` |
| `dto` | API request/response records |
| `exception` | Domain exceptions and `GlobalExceptionHandler` |
| `validation` | Custom Bean Validation annotations and validators |

Tests mirror the main packages; integration tests (`*IT`) live in `integration`.

## Consequences

- Moving files changed no behaviour; the unit tests pass unchanged apart from package and import lines.
- `AccountResponse.from` had to become `public`. Visibility can no longer protect feature
  internals, so rules such as "only `LedgerService` writes ledger lines" are now enforced by code
  review and tests rather than by the compiler (also recorded in `CLAUDE.md`).
- If the number of features grows a lot, revisit this; ArchUnit tests could then enforce
  layer and access rules automatically.
