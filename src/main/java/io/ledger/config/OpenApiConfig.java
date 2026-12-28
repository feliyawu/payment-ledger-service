package io.ledger.config;

import java.util.LinkedHashMap;
import java.util.Map;

import io.ledger.exception.IdempotencyRequestInProgressException;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.ProblemDetail;

/**
 * Swagger setup: the API key ("Authorize" button), and the error responses that are the same for
 * many operations. Errors that only some endpoints return (404, 422, and their own 409s) are
 * {@code @ApiResponse} annotations on the controllers; this class merges its examples next to them.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    private static final String SCHEME = "apiKey";
    public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    public static final String PROBLEM_JSON = "application/problem+json";
    public static final String EXAMPLE_IN_PROGRESS = "idempotentRequestInProgress";
    public static final String EXAMPLE_KEY_REUSED = "idempotencyKeyReused";

    @Bean
    OpenAPI ledgerOpenApi() {
        return new OpenAPI()
                .components(new Components().addSecuritySchemes(SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER)
                        .name("X-API-Key")))
                .addSecurityItem(new SecurityRequirement().addList(SCHEME));
    }

    /**
     * 400, 401, 403 and 429 can happen on every API operation: bad input, a missing or wrong API key,
     * a key that may not call the endpoint or use the account (ADR 0020), or a CLIENT over its rate
     * limit (ADR 0023).
     */
    @Bean
    OpenApiCustomizer commonErrorResponses() {
        return openApi -> forEachOperation(openApi, (operation, problem) -> {
            Map<String, Example> badRequest = new LinkedHashMap<>();
            if (operation.getRequestBody() != null) {
                badRequest.put("validationFailed", example("Validation failed: fix the fields listed in errors",
                        problem("Bad Request", 400, "Request validation failed", validationErrorsExample())));
                badRequest.put("unreadableBody", example("Body is not valid JSON",
                        problem("Bad Request", 400, "Failed to read request", null)));
            }
            if (takesIdempotencyKey(operation)) {
                badRequest.put("missingHeader", example("A required header is missing",
                        problem("Bad Request", 400, "Required header 'Idempotency-Key' is not present.", null)));
            }
            if (hasPathParameter(operation)) {
                badRequest.put("badPathValue", example("A path value has the wrong type",
                        problem("Bad Request", 400, "Failed to convert 'id' with value: 'abc'", null)));
            }
            if (badRequest.isEmpty()) {
                badRequest.put("badRequest", example("The request is malformed",
                        problem("Bad Request", 400, "Failed to read request", null)));
            }
            merge(operation, "400", "Bad request: do not retry unchanged; fix the request.", badRequest, problem);

            Map<String, Example> unauthorized = new LinkedHashMap<>();
            unauthorized.put("noApiKey", example("No X-API-Key header",
                    problem("Authentication required", 401, "Send your API key in the X-API-Key header", null)));
            unauthorized.put("invalidApiKey", example("Unknown or deactivated API key",
                    problem("Invalid API key", 401, "The X-API-Key header does not match an active client", null)));
            merge(operation, "401", "Missing or invalid API key.", unauthorized, problem);

            Map<String, Example> forbidden = new LinkedHashMap<>();
            forbidden.put("notOwner", example("The key's client does not own this account or hold",
                    problem("Forbidden", 403, "You may not read account 948", null)));
            forbidden.put("roleRequired", example("The endpoint needs an ADMIN key",
                    problem("Forbidden", 403, "This API key may not call this endpoint", null)));
            merge(operation, "403", "This API key may not do this: it does not own the account or hold, "
                    + "or the endpoint is ADMIN-only.", forbidden, problem);

            Map<String, Example> tooMany = new LinkedHashMap<>();
            tooMany.put("rateLimited", example("Over the per-minute limit: retry after Retry-After seconds",
                    problem("Too many requests", 429,
                            "Rate limit of 600 requests per minute exceeded; retry after 17 seconds", null)));
            ApiResponse limited = merge(operation, "429", "Rate limit exceeded (CLIENT keys only, ADR 0023). "
                    + "Nothing was done; retry the same request after Retry-After.", tooMany, problem);
            limited.addHeaderObject("Retry-After", new Header()
                    .description("Seconds until the current rate-limit window ends.")
                    .schema(new IntegerSchema().example(17)));
        });
    }

    /**
     * Adds the two idempotency 409s to every operation that takes an {@code Idempotency-Key} header
     * (ADR 0008, ADR 0021), so a new write endpoint is documented without anyone remembering to.
     */
    @Bean
    OpenApiCustomizer idempotencyConflictResponses() {
        return openApi -> forEachOperation(openApi, (operation, problem) -> {
            if (!takesIdempotencyKey(operation)) {
                return;
            }
            Map<String, Example> examples = new LinkedHashMap<>();
            examples.put(EXAMPLE_IN_PROGRESS, example(
                    "Idempotent request in progress: retry the same request after Retry-After",
                    problem("Idempotent request in progress", 409,
                            "A request with Idempotency-Key 'k-123' is still being processed; retry the same request later", null))
                    .description("The original request with this key is still running. Nothing was done for this copy. "
                            + "Retrying after Retry-After returns the original response with Idempotent-Replayed: true."));
            examples.put(EXAMPLE_KEY_REUSED, example(
                    "Idempotency key reused: do NOT retry; use a new key for a new request",
                    problem("Idempotency key reused", 409,
                            "Idempotency-Key 'k-123' was already used with a different request", null))
                    .description("This key was already used for a different request (another endpoint or another body)."));
            ApiResponse conflict = merge(operation, "409", "Conflict. Check the problem title: \"Idempotent request "
                    + "in progress\" (retry after Retry-After) or \"Idempotency key reused\" (do not retry).", examples, problem);
            conflict.addHeaderObject("Retry-After", new Header()
                    .description("Only on \"Idempotent request in progress\": seconds to wait before retrying the same request.")
                    .schema(new IntegerSchema().example(IdempotencyRequestInProgressException.RETRY_AFTER_SECONDS)));
        });
    }

    private interface OperationCustomization {
        void apply(Operation operation, Schema<?> problemSchema);
    }

    /**
     * Customizers run on the finished document, after springdoc has read the annotations, so the
     * responses an endpoint declares itself are already there and get merged, not replaced.
     */
    private static void forEachOperation(OpenAPI openApi, OperationCustomization customization) {
        if (openApi.getPaths() == null) {
            return;
        }
        Schema<?> problem = problemDetailSchema(openApi);
        openApi.getPaths().values().forEach(path -> path.readOperations()
                .forEach(operation -> customization.apply(operation, problem)));
    }

    /**
     * Adds examples to one status code of an operation. OpenAPI allows one entry per status code,
     * with any number of examples, so an endpoint's own examples are kept after these and its own
     * description is appended after "Also:".
     */
    private static ApiResponse merge(Operation operation, String status, String description,
                                     Map<String, Example> examples, Schema<?> problem) {
        if (operation.getResponses() == null) {
            operation.setResponses(new ApiResponses());
        }
        ApiResponse response = operation.getResponses().computeIfAbsent(status, code -> new ApiResponse());
        String own = response.getDescription();
        response.setDescription(own == null || own.isBlank() ? description : description + " Also: " + own);
        if (response.getContent() == null) {
            response.setContent(new Content());
        }
        MediaType media = response.getContent().computeIfAbsent(PROBLEM_JSON, type -> new MediaType());
        if (media.getSchema() == null) {
            media.setSchema(problem);
        }
        Map<String, Example> merged = new LinkedHashMap<>(examples);
        if (media.getExamples() != null) {
            merged.putAll(media.getExamples());
        }
        media.setExamples(merged);
        return response;
    }

    private static boolean takesIdempotencyKey(Operation operation) {
        return operation.getParameters() != null && operation.getParameters().stream()
                .anyMatch(p -> "header".equals(p.getIn()) && IDEMPOTENCY_HEADER.equalsIgnoreCase(p.getName()));
    }

    private static boolean hasPathParameter(Operation operation) {
        return operation.getParameters() != null && operation.getParameters().stream()
                .anyMatch(p -> "path".equals(p.getIn()));
    }

    private static Map<String, String> validationErrorsExample() {
        Map<String, String> errors = new LinkedHashMap<>();
        errors.put("amount", "must be greater than 0");
        errors.put("toAccountId", "must not be null");
        return errors;
    }

    private static Example example(String summary, Map<String, Object> value) {
        return new Example().summary(summary).value(value);
    }

    private static Map<String, Object> problem(String title, int status, String detail, Map<String, String> errors) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        if (errors != null) {
            body.put("errors", errors);
        }
        return body;
    }

    /** The RFC 7807 body schema, registered once under components so every error can refer to it. */
    @SuppressWarnings("rawtypes")
    private static Schema<?> problemDetailSchema(OpenAPI openApi) {
        if (openApi.getComponents() == null) {
            openApi.setComponents(new Components());
        }
        Map<String, Schema> known = openApi.getComponents().getSchemas();
        if (known == null || !known.containsKey("ProblemDetail")) {
            ModelConverters.getInstance().readAll(ProblemDetail.class)
                    .forEach(openApi.getComponents()::addSchemas);
        }
        return new Schema<>().$ref("#/components/schemas/ProblemDetail");
    }
}
