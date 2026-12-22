package io.ledger.controller;

import java.util.List;

import io.ledger.model.Caller;
import io.ledger.dto.NotificationResponse;
import io.ledger.service.NotificationService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    /**
     * Newest first. Filled asynchronously by the Kafka consumer, so a notification appears shortly
     * (usually well under a second) after the transfer, not in the same request.
     */
    @GetMapping("/accounts/{id}/notifications")
    @ApiResponse(responseCode = "200", content = @Content(array = @ArraySchema(schema = @Schema(implementation = NotificationResponse.class))))
    @ApiResponse(responseCode = "404", description = "Not found: do not retry unchanged.",
            content = @Content(mediaType = ApiErrorExamples.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "accountNotFound", summary = "The account does not exist", value = ApiErrorExamples.ACCOUNT_NOT_FOUND)))
    public List<NotificationResponse> list(
            @AuthenticationPrincipal Caller caller,
            @PathVariable long id,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return notificationService.forAccount(caller, id, limit);
    }
}
