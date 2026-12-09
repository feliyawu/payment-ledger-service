package io.ledger.controller;

import java.util.Map;

import io.ledger.model.Caller;
import io.ledger.dto.ReconciliationResponse;
import io.ledger.service.ReconciliationService;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/reconciliations")
public class ReconciliationController {

    private final ReconciliationService reconciliationService;
    private final IdempotentRequests idempotentRequests;

    public ReconciliationController(ReconciliationService reconciliationService, IdempotentRequests idempotentRequests) {
        this.reconciliationService = reconciliationService;
        this.idempotentRequests = idempotentRequests;
    }

    /** Runs a reconciliation now (the nightly job does the same). Write endpoint, so idempotent. */
    @PostMapping
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = ReconciliationResponse.class)))
    public ResponseEntity<String> run(
            @AuthenticationPrincipal Caller caller,   // ADMIN only (SecurityConfig)
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /reconciliations", Map.of(), HttpStatus.CREATED,
                reconciliationService::reconcile,
                run -> ServletUriComponentsBuilder.fromCurrentRequest()
                        .path("/{id}")
                        .buildAndExpand(run.id())
                        .toUri());
    }

    @GetMapping("/{id}")
    public ReconciliationResponse get(@PathVariable long id) {
        return reconciliationService.get(id);
    }
}
