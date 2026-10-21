# 1. Store money as BIGINT minor units

- Status: Accepted
- Date: 2026-10-21

## Context

A ledger must add and subtract amounts without losing a single cent. Binary floating point
(`float`/`double`) cannot represent most decimal fractions exactly (`0.1 + 0.2 != 0.3`), so
rounding errors accumulate. `NUMERIC`/`BigDecimal` is exact but slower, and its scale must be
managed on every operation.

## Decision

- Store every amount as a `BIGINT` count of the currency's minor unit (cents for USD; IDR has
  no minor unit in practice, so 1 = Rp1).
- In Java, use `long` and `Math.addExact` / `Math.subtractExact` so overflow throws instead of wrapping.
- Every account has exactly one ISO 4217 currency; amounts in different currencies are never added.

## Consequences

- Arithmetic is exact, fast, and indexes well.
- The API must state that amounts are minor units, and the client converts for display.
- Currency conversion (FX) is out of scope; it would need explicit rate and rounding rules.
- `BIGINT` max is about 9.2 × 10^18 minor units, far beyond any realistic balance.
