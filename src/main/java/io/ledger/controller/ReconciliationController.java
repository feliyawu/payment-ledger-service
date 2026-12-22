package io.ledger.controller;

import java.util.Map;

import io.ledger.model.Caller;
import io.ledger.dto.ReconciliationResponse;
import io.ledger.service.ReconciliationService;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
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
    @ApiResponse(responseCode = "409", description = "Reconciliation already running: only one run at a time.",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "reconciliationRunning", summary = "Reconciliation already running: retry when it has finished",
                            value = "{\"type\":\"about:blank\",\"title\":\"Reconciliation already running\",\"status\":409,\"detail\":\"A reconciliation is already running; try again when it has finished\"}")))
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
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ReconciliationResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "reconciliationNotFound", summary = "The reconciliation run does not exist", value = ApiErrorExamples.RECONCILIATION_NOT_FOUND)))
    public ReconciliationResponse get(@PathVariable long id) {
        return reconciliationService.get(id);
    }
}
