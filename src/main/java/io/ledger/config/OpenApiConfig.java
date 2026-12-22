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
 * Swagger setup: the API key ("Authorize" button), and the 409 responses that every idempotent
 * write can return (ADR 0008, ADR 0021).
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
     * Adds the two idempotency 409s to every operation that takes an {@code Idempotency-Key} header,
     * so a new write endpoint is documented without anyone remembering to. Runs on the finished
     * document, after springdoc has built the responses from the annotations, so an endpoint's own
     * 409 examples (e.g. "Transfer already reversed") are kept and these are added next to them:
     * OpenAPI allows one 409 entry per operation, with any number of examples.
     */
    @Bean
    OpenApiCustomizer idempotencyConflictResponses() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            Schema<?> problem = problemDetailSchema(openApi);
            openApi.getPaths().values().forEach(path -> path.readOperations().stream()
                    .filter(OpenApiConfig::takesIdempotencyKey)
                    .forEach(operation -> addIdempotencyConflicts(operation, problem)));
        };
    }

    private static boolean takesIdempotencyKey(Operation operation) {
        return operation.getParameters() != null && operation.getParameters().stream()
                .anyMatch(p -> "header".equals(p.getIn()) && IDEMPOTENCY_HEADER.equalsIgnoreCase(p.getName()));
    }

    private static void addIdempotencyConflicts(Operation operation, Schema<?> problem) {
        if (operation.getResponses() == null) {
            operation.setResponses(new ApiResponses());
        }
        ApiResponse conflict = operation.getResponses().computeIfAbsent("409", code -> new ApiResponse());
        conflict.setDescription(conflictDescription(conflict.getDescription()));
        conflict.addHeaderObject("Retry-After", new Header()
                .description("Only on \"Idempotent request in progress\": seconds to wait before retrying the same request.")
                .schema(new IntegerSchema().example(IdempotencyRequestInProgressException.RETRY_AFTER_SECONDS)));

        if (conflict.getContent() == null) {
            conflict.setContent(new Content());
        }
        MediaType media = conflict.getContent().computeIfAbsent(PROBLEM_JSON, type -> new MediaType());
        if (media.getSchema() == null) {
            media.setSchema(problem);
        }
        Map<String, Example> examples = new LinkedHashMap<>();
        examples.put(EXAMPLE_IN_PROGRESS, new Example()
                .summary("Idempotent request in progress: retry the same request after Retry-After")
                .description("The original request with this key is still running. Nothing was done for this copy. "
                        + "Retrying after Retry-After returns the original response with Idempotent-Replayed: true.")
                .value(problemExample("Idempotent request in progress",
                        "A request with Idempotency-Key 'k-123' is still being processed; retry the same request later")));
        examples.put(EXAMPLE_KEY_REUSED, new Example()
                .summary("Idempotency key reused: do NOT retry; use a new key for a new request")
                .description("This key was already used for a different request (another endpoint or another body).")
                .value(problemExample("Idempotency key reused",
                        "Idempotency-Key 'k-123' was already used with a different request")));
        if (media.getExamples() != null) {
            examples.putAll(media.getExamples());   // keep the endpoint's own 409 examples
        }
        media.setExamples(examples);
    }

    private static String conflictDescription(String endpointSpecific) {
        String idempotency = "Conflict. Check the problem title: \"Idempotent request in progress\" (retry after "
                + "Retry-After) or \"Idempotency key reused\" (do not retry).";
        return endpointSpecific == null || endpointSpecific.isBlank()
                ? idempotency
                : idempotency + " Also: " + endpointSpecific;
    }

    private static Map<String, Object> problemExample(String title, String detail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", title);
        body.put("status", 409);
        body.put("detail", detail);
        return body;
    }

    /** The RFC 7807 body schema, registered once under components so every 409 can refer to it. */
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
