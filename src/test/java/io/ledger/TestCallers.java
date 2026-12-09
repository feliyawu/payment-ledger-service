package io.ledger;

import io.ledger.model.Caller;
import io.ledger.model.ClientRole;

/** Callers for tests that call services directly (no HTTP, so no API key involved). */
public final class TestCallers {

    /** May do everything; ownership checks pass. */
    public static final Caller ADMIN = new Caller(1L, ClientRole.ADMIN);

    private TestCallers() {
    }
}
