package io.ledger.controller;

import io.ledger.dto.ClientResponse;
import io.ledger.dto.CreateClientRequest;
import io.ledger.model.Caller;
import io.ledger.service.ApiClientService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Creating API clients (ADR 0020). ADMIN only, by URL rule in SecurityConfig. */
@RestController
public class AdminClientController {

    private final ApiClientService apiClientService;
    private final IdempotentRequests idempotentRequests;

    public AdminClientController(ApiClientService apiClientService, IdempotentRequests idempotentRequests) {
        this.apiClientService = apiClientService;
        this.idempotentRequests = idempotentRequests;
    }

    /**
     * Returns the new client's API key once. A retry with the same Idempotency-Key replays the
     * response WITHOUT the key: the idempotency store must never hold a usable secret.
     */
    @PostMapping("/admin/clients")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = ClientResponse.class)))
    public ResponseEntity<String> create(
            @AuthenticationPrincipal Caller caller,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody CreateClientRequest request) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /admin/clients", request, HttpStatus.CREATED,
                () -> apiClientService.create(request), null, ClientResponse::withoutKey);
    }
}
