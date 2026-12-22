package io.ledger.controller;

import io.ledger.model.Caller;
import io.ledger.dto.AccountResponse;
import io.ledger.dto.CreateAccountRequest;
import io.ledger.service.AccountService;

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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService accountService;
    private final IdempotentRequests idempotentRequests;

    public AccountController(AccountService accountService, IdempotentRequests idempotentRequests) {
        this.accountService = accountService;
        this.idempotentRequests = idempotentRequests;
    }

    // The body is pre-serialized JSON (so replays are byte-identical); the annotation keeps
    // the response schema visible in Swagger.
    @PostMapping
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = AccountResponse.class)))
    public ResponseEntity<String> create(
            @AuthenticationPrincipal Caller caller,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody CreateAccountRequest request) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /accounts", request, HttpStatus.CREATED,
                () -> accountService.create(caller, request),
                created -> ServletUriComponentsBuilder.fromCurrentRequest()
                        .path("/{id}")
                        .buildAndExpand(created.id())
                        .toUri());
    }

    @GetMapping("/{id}")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AccountResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "accountNotFound", summary = "The account does not exist", value = ApiErrorExamples.ACCOUNT_NOT_FOUND)))
    public AccountResponse get(@AuthenticationPrincipal Caller caller, @PathVariable long id) {
        return accountService.get(caller, id);
    }
}
