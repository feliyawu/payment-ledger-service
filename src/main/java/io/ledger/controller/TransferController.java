package io.ledger.controller;

import io.ledger.model.Caller;
import io.ledger.dto.ReversalRequest;
import io.ledger.dto.ReversalResponse;
import io.ledger.dto.TransferRequest;
import io.ledger.dto.TransferResponse;
import io.ledger.service.TransferService;

import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TransferController {

    private final TransferService transferService;
    private final IdempotentRequests idempotentRequests;

    public TransferController(TransferService transferService, IdempotentRequests idempotentRequests) {
        this.transferService = transferService;
        this.idempotentRequests = idempotentRequests;
    }

    // The body is pre-serialized JSON (so replays are byte-identical); the annotation keeps
    // the response schema visible in Swagger.
    @PostMapping("/transfers")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = TransferResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "accountNotFound", summary = "An account in the request does not exist", value = ApiErrorExamples.ACCOUNT_NOT_FOUND)))
    @ApiResponse(responseCode = "422", description = "Business rule violated: the request is valid but not allowed now; do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                            @ExampleObject(name = "insufficientFunds", summary = "The payer's balance is too low", value = ApiErrorExamples.INSUFFICIENT_FUNDS),
                            @ExampleObject(name = "sameAccount", summary = "From and to are the same account", value = ApiErrorExamples.SAME_ACCOUNT)}))
    public ResponseEntity<String> transfer(
            @AuthenticationPrincipal Caller caller,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /transfers", request, HttpStatus.CREATED,
                () -> transferService.transfer(caller, request), null);
    }

    /**
     * Undoes a transfer with a new reversing journal entry. The body is optional. The entry id is
     * part of the idempotency fingerprint, so one key cannot be replayed onto a different transfer.
     */
    @PostMapping("/transfers/{entryId}/reversal")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = ReversalResponse.class)))
    @ApiResponse(responseCode = "409", description = "Transfer already reversed: a transfer can be refunded only once.",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "transferAlreadyReversed", summary = "Transfer already reversed: do not retry",
                            value = "{\"type\":\"about:blank\",\"title\":\"Transfer already reversed\",\"status\":409,\"detail\":\"Journal entry 2329 has already been reversed\"}")))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "entryNotFound", summary = "The journal entry does not exist", value = ApiErrorExamples.ENTRY_NOT_FOUND)))
    @ApiResponse(responseCode = "422", description = "Business rule violated: the request is valid but not allowed now; do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                            @ExampleObject(name = "insufficientFunds", summary = "The receiver has already spent the money", value = ApiErrorExamples.INSUFFICIENT_FUNDS),
                            @ExampleObject(name = "reversalOfReversal", summary = "The entry is itself a reversal", value = ApiErrorExamples.REVERSAL_OF_REVERSAL)}))
    public ResponseEntity<String> reverse(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long entryId,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody(required = false) ReversalRequest request) {
        // "no body" and "{}" are the same request, so they must produce the same fingerprint.
        ReversalRequest body = request == null ? ReversalRequest.EMPTY : request;
        return idempotentRequests.handle(caller, idempotencyKey, "POST /transfers/" + entryId + "/reversal", body,
                HttpStatus.CREATED, () -> transferService.reverse(caller, entryId, body), null);
    }
}
