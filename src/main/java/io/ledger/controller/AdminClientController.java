package io.ledger.controller;

import java.util.List;

import io.ledger.dto.ClientResponse;
import io.ledger.dto.CreateClientRequest;
import io.ledger.dto.RotateKeyRequest;
import io.ledger.model.Caller;
import io.ledger.service.ApiClientService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.ArraySchema;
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
import org.springframework.web.bind.annotation.RestController;

/** Managing API clients (ADR 0020, ADR 0022). ADMIN only, by URL rule in SecurityConfig. */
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

    /** All clients, without keys (only hashes are stored). */
    @GetMapping("/admin/clients")
    @ApiResponse(responseCode = "200", content = @Content(array = @ArraySchema(schema = @Schema(implementation = ClientResponse.class))))
    public List<ClientResponse> list() {
        return apiClientService.list();
    }

    @GetMapping("/admin/clients/{id}")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ClientResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "clientNotFound", summary = "The API client does not exist", value = ApiErrorExamples.CLIENT_NOT_FOUND)))
    public ClientResponse get(@PathVariable long id) {
        return apiClientService.get(id);
    }

    /**
     * Gives the client a new key, returned once (a replay returns it as {@code null}, like
     * creation). The old key keeps working for {@code previousKeyValidFor}, default 24 h, so the
     * client can switch without downtime; {@code PT0S} revokes it at once. Body optional.
     */
    @PostMapping("/admin/clients/{id}/key-rotation")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ClientResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "clientNotFound", summary = "The API client does not exist", value = ApiErrorExamples.CLIENT_NOT_FOUND)))
    @ApiResponse(responseCode = "400", description = "The grace period is outside PT0S..P7D.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "graceOutOfRange", summary = "previousKeyValidFor is negative or longer than 7 days", value = ApiErrorExamples.GRACE_OUT_OF_RANGE)))
    public ResponseEntity<String> rotateKey(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody(required = false) RotateKeyRequest request) {
        RotateKeyRequest body = request == null ? RotateKeyRequest.DEFAULT : request;
        return idempotentRequests.handle(caller, idempotencyKey, "POST /admin/clients/" + id + "/key-rotation", body,
                HttpStatus.OK, () -> apiClientService.rotateKey(caller, id, body), null, ClientResponse::withoutKey);
    }

    /** Every key of the client stops working on its next request. */
    @PostMapping("/admin/clients/{id}/deactivation")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ClientResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "clientNotFound", summary = "The API client does not exist", value = ApiErrorExamples.CLIENT_NOT_FOUND)))
    @ApiResponse(responseCode = "422", description = "Business rule violated: the request is valid but not allowed now; do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                            @ExampleObject(name = "ownClient", summary = "The caller's own client", value = ApiErrorExamples.OWN_CLIENT),
                            @ExampleObject(name = "lastActiveAdmin", summary = "The last active admin", value = ApiErrorExamples.LAST_ACTIVE_ADMIN)}))
    public ResponseEntity<String> deactivate(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /admin/clients/" + id + "/deactivation", "",
                HttpStatus.OK, () -> apiClientService.deactivate(caller, id), null);
    }

    @PostMapping("/admin/clients/{id}/activation")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ClientResponse.class)))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "clientNotFound", summary = "The API client does not exist", value = ApiErrorExamples.CLIENT_NOT_FOUND)))
    public ResponseEntity<String> activate(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey) {
        return idempotentRequests.handle(caller, idempotencyKey, "POST /admin/clients/" + id + "/activation", "",
                HttpStatus.OK, () -> apiClientService.activate(caller, id), null);
    }
}
