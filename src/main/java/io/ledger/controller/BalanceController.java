package io.ledger.controller;

import io.ledger.dto.BalanceResponse;
import io.ledger.service.LedgerService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BalanceController {

    private final LedgerService ledgerService;

    public BalanceController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping("/accounts/{id}/balance")
    public BalanceResponse balance(@PathVariable long id) {
        return ledgerService.balanceOf(id);
    }
}
