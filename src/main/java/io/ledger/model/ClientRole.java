package io.ledger.model;

/** What an API client may do (ADR 0020). */
public enum ClientRole {
    /** Uses its own accounts only. */
    CLIENT,
    /** Platform operator: every account, SYSTEM accounts, reconciliation, creating clients. */
    ADMIN
}
