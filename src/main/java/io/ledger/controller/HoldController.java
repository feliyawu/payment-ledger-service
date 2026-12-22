package io.ledger.controller;

import io.ledger.model.Caller;
import io.ledger.dto.CaptureRequest;
import io.ledger.dto.HoldRequest;
import io.ledger.dto.HoldResponse;
import io.ledger.service.HoldService;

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

/** Authorize -> capture / void (ADR 0019). Every write needs an Idempotency-Key, like transfers. */
@RestController
@RequestMapping("/holds")
public class HoldController {

    private final HoldService holdService;
    private final IdempotentRequests idempotentRequests;

    public HoldController(HoldService holdService, IdempotentRequests idempotentRequests) {
        this.holdService = holdService;
        this.idempotentRequests = idempotentRequests;
    }

    @PostMapping
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "accountNotFound", summary = "An account in the request does not exist", value = ApiErrorExamples.ACCOUNT_NOT_FOUND)))
    @ApiResponse(responseCode = "422", description = "Business rule violated: the request is valid but not allowed now; do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                            @ExampleObject(name = "insufficientFunds", summary = "The payer's balance is too low", value = ApiErrorExamples.INSUFFICIENT_FUNDS),
                            @ExampleObject(name = "samePayerAndPayee", summary = "Payer and payee are the same account", value = ApiErrorExamples.SAME_PAYER_AND_PAYEE)}))
    public ResponseEntity<String> authorize(
            @AuthenticationPrincipal Caller caller,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody HoldRequest request) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /holds", request, HttpStatus.CREATED,
                () -> holdService.authorize(caller, request),
                hold -> ServletUriComponentsBuilder.fromCurrentRequest()
                        .path("/{id}").buildAndExpand(hold.id()).toUri());
    }

    /** Body optional: no body or {@code {}} captures the full amount. */
    @PostMapping("/{id}/capture")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    @ApiResponse(responseCode = "409", description = "Hold not active: it was already captured, voided or has expired.",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "holdNotActive", summary = "Hold not active: do not retry",
                            value = "{\"type\":\"about:blank\",\"title\":\"Hold not active\",\"status\":409,\"detail\":\"Hold 12 is VOIDED, not AUTHORIZED\"}")))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "holdNotFound", summary = "The hold does not exist", value = ApiErrorExamples.HOLD_NOT_FOUND)))
    @ApiResponse(responseCode = "422", description = "Business rule violated: the request is valid but not allowed now; do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "captureTooLarge", summary = "More than the held amount", value = ApiErrorExamples.CAPTURE_TOO_LARGE)))
    public ResponseEntity<String> capture(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody(required = false) CaptureRequest request) {
        CaptureRequest body = request == null ? CaptureRequest.FULL : request;
        return idempotentRequests.handle(caller, idempotencyKey, "POST /holds/" + id + "/capture", body, HttpStatus.OK,
                () -> holdService.capture(caller, id, body), null);
    }

    @PostMapping("/{id}/void")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    @ApiResponse(responseCode = "409", description = "Hold not active: it was already captured, voided or has expired.",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "holdNotActive", summary = "Hold not active: do not retry",
                            value = "{\"type\":\"about:blank\",\"title\":\"Hold not active\",\"status\":409,\"detail\":\"Hold 12 is VOIDED, not AUTHORIZED\"}")))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "holdNotFound", summary = "The hold does not exist", value = ApiErrorExamples.HOLD_NOT_FOUND)))
    public ResponseEntity<String> voidHold(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /holds/" + id + "/void", "", HttpStatus.OK,
                () -> holdService.voidHold(caller, id), null);
    }

    @GetMapping("/{id}")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "holdNotFound", summary = "The hold does not exist", value = ApiErrorExamples.HOLD_NOT_FOUND)))
    public HoldResponse get(@AuthenticationPrincipal Caller caller, @PathVariable long id) {
        return holdService.get(caller, id);
    }
}
