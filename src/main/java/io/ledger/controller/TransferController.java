package io.ledger.controller;

import io.ledger.dto.TransferRequest;
import io.ledger.dto.TransferResponse;
import io.ledger.service.TransferService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    public ResponseEntity<String> transfer(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return idempotentRequests.handle(idempotencyKey, "POST /transfers", request, HttpStatus.CREATED,
                () -> transferService.transfer(request), null);
    }
}
