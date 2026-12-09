package io.ledger.controller;

import io.ledger.dto.CaptureRequest;
import io.ledger.dto.HoldRequest;
import io.ledger.dto.HoldResponse;
import io.ledger.service.HoldService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    public ResponseEntity<String> authorize(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody HoldRequest request) {
        return idempotentRequests.handle(idempotencyKey, "POST /holds", request, HttpStatus.CREATED,
                () -> holdService.authorize(request),
                hold -> ServletUriComponentsBuilder.fromCurrentRequest()
                        .path("/{id}").buildAndExpand(hold.id()).toUri());
    }

    /** Body optional: no body or {@code {}} captures the full amount. */
    @PostMapping("/{id}/capture")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    public ResponseEntity<String> capture(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody(required = false) CaptureRequest request) {
        CaptureRequest body = request == null ? CaptureRequest.FULL : request;
        return idempotentRequests.handle(idempotencyKey, "POST /holds/" + id + "/capture", body, HttpStatus.OK,
                () -> holdService.capture(id, body), null);
    }

    @PostMapping("/{id}/void")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    public ResponseEntity<String> voidHold(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey) {
        return idempotentRequests.handle(idempotencyKey, "POST /holds/" + id + "/void", "", HttpStatus.OK,
                () -> holdService.voidHold(id), null);
    }

    @GetMapping("/{id}")
    public HoldResponse get(@PathVariable long id) {
        return holdService.get(id);
    }
}
