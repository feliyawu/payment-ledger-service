package io.ledger.model;

/** Life cycle of a hold: AUTHORIZED, then exactly one of the three final states (ADR 0019). */
public enum HoldStatus {
    AUTHORIZED,
    CAPTURED,
    VOIDED,
    EXPIRED
}
