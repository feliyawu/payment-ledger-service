package io.ledger.controller;

import java.time.Instant;

import io.ledger.model.Caller;
import io.ledger.dto.BalanceResponse;
import io.ledger.dto.StatementResponse;
import io.ledger.service.StatementService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import io.swagger.v3.oas.annotations.Parameter;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BalanceController {

    private final StatementService statementService;

    public BalanceController(StatementService statementService) {
        this.statementService = statementService;
    }

    /** Current balance (may be served from the Redis cache), or the balance at {@code asOf}. */
    @GetMapping("/accounts/{id}/balance")
    public BalanceResponse balance(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @Parameter(description = "ISO-8601 instant, e.g. 2026-12-01T00:00:00Z. Omit for the current balance.")
            @RequestParam(required = false) Instant asOf) {
        return asOf == null
                ? statementService.currentBalance(caller, id)
                : statementService.balanceAsOf(caller, id, asOf);
    }

    /** Ledger lines of the account, newest first, each with the balance right after it (ADR 0018). */
    @GetMapping("/accounts/{id}/statement")
    public StatementResponse statement(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit,
            @Parameter(description = "nextCursor from the previous page; omit for the newest page")
            @RequestParam(required = false) String cursor) {
        return statementService.statement(caller, id, limit, cursor);
    }
}
