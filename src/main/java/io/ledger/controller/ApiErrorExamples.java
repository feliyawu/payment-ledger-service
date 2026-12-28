package io.ledger.controller;

/**
 * Example error bodies for the {@code @ApiResponse} annotations on the controllers (Swagger only).
 * Titles and messages match what {@code GlobalExceptionHandler} and the services really return;
 * {@code OpenApiDocsIT} checks the titles. Errors every operation can return (400, 401, 403) and
 * the idempotency 409s are added in {@code OpenApiConfig} instead.
 *
 * <p>Declaring any {@code @ApiResponse} on a method stops springdoc from deriving the success
 * response from the return type, so methods that use these examples declare their 2xx too.
 *
 * <p>Annotation values must be compile-time constants, so the JSON is built by concatenating
 * constants, not by calling a method.
 */
final class ApiErrorExamples {

    static final String PROBLEM_JSON = "application/problem+json";

    private static final String START = "{\"type\":\"about:blank\",\"title\":\"";
    private static final String STATUS = "\",\"status\":";
    private static final String DETAIL = ",\"detail\":\"";
    private static final String END = "\"}";

    static final String ACCOUNT_NOT_FOUND = START + "Resource not found" + STATUS + 404 + DETAIL + "Account 999 not found" + END;
    static final String HOLD_NOT_FOUND = START + "Resource not found" + STATUS + 404 + DETAIL + "Hold 999 not found" + END;
    static final String ENTRY_NOT_FOUND = START + "Resource not found" + STATUS + 404 + DETAIL + "Journal entry 999 not found" + END;
    static final String CLIENT_NOT_FOUND = START + "Resource not found" + STATUS + 404 + DETAIL + "API client 999 not found" + END;
    static final String RECONCILIATION_NOT_FOUND = START + "Resource not found" + STATUS + 404 + DETAIL + "Reconciliation 999 not found" + END;

    static final String INSUFFICIENT_FUNDS = START + "Business rule violated" + STATUS + 422 + DETAIL + "Insufficient funds in account 950: balance 2500, change -10000" + END;
    static final String SAME_ACCOUNT = START + "Business rule violated" + STATUS + 422 + DETAIL + "Cannot transfer to the same account" + END;
    static final String REVERSAL_OF_REVERSAL = START + "Business rule violated" + STATUS + 422 + DETAIL + "Journal entry 2330 is itself a reversal and cannot be reversed" + END;
    static final String SAME_PAYER_AND_PAYEE = START + "Business rule violated" + STATUS + 422 + DETAIL + "Payer and payee must be different accounts" + END;
    static final String CAPTURE_TOO_LARGE = START + "Business rule violated" + STATUS + 422 + DETAIL + "Cannot capture 3000, hold 12 is for 2000" + END;

    static final String OWN_CLIENT = START + "Business rule violated" + STATUS + 422 + DETAIL + "You cannot deactivate the client whose key you are using" + END;
    static final String LAST_ACTIVE_ADMIN = START + "Business rule violated" + STATUS + 422 + DETAIL + "API client 1 is the last active admin" + END;

    static final String GRACE_OUT_OF_RANGE = START + "Invalid request" + STATUS + 400 + DETAIL + "previousKeyValidFor must be between PT0S and PT168H" + END;
    static final String BAD_CURSOR = START + "Invalid request" + STATUS + 400 + DETAIL + "Unknown cursor format" + END;

    private ApiErrorExamples() {
    }
}
