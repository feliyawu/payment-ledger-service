package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.ledger.TestcontainersConfiguration;
import io.ledger.config.OpenApiConfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** The published OpenAPI document tells clients which 409s exist and which ones to retry. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class OpenApiDocsIT {

    private static final List<String> IDEMPOTENT_WRITES = List.of(
            "post /accounts", "post /transfers", "post /transfers/{entryId}/reversal",
            "post /holds", "post /holds/{id}/capture", "post /holds/{id}/void",
            "post /reconciliations", "post /admin/clients", "post /admin/clients/{id}/key-rotation",
            "post /admin/clients/{id}/deactivation", "post /admin/clients/{id}/activation");

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    private JsonNode paths;

    @BeforeEach
    void loadDocs() throws Exception {
        ResponseEntity<String> docs = rest.getForEntity("/v3/api-docs", String.class);
        assertThat(docs.getStatusCode()).isEqualTo(HttpStatus.OK);
        paths = objectMapper.readTree(docs.getBody()).get("paths");
    }

    @Test
    void everyWriteWithAnIdempotencyKeyDocumentsBothIdempotency409s() {
        assertThat(operationsWithIdempotencyKey()).containsExactlyInAnyOrderElementsOf(IDEMPOTENT_WRITES);

        for (String operation : IDEMPOTENT_WRITES) {
            JsonNode conflict = operation(operation).at("/responses/409");
            assertThat(conflict.isMissingNode()).as(operation).isFalse();
            assertThat(conflict.at("/headers/Retry-After").isMissingNode()).as(operation).isFalse();
            JsonNode examples = conflict.at("/content/" + escape(OpenApiConfig.PROBLEM_JSON) + "/examples");
            assertThat(examples.has(OpenApiConfig.EXAMPLE_IN_PROGRESS)).as(operation).isTrue();
            assertThat(examples.has(OpenApiConfig.EXAMPLE_KEY_REUSED)).as(operation).isTrue();
            assertThat(examples.at("/" + OpenApiConfig.EXAMPLE_IN_PROGRESS + "/value/title").asText())
                    .isEqualTo("Idempotent request in progress");
        }
    }

    @Test
    void endpointSpecific409sAreKeptNextToTheIdempotencyOnes() {
        Map<String, String> ownExample = Map.of(
                "post /transfers/{entryId}/reversal", "transferAlreadyReversed",
                "post /holds/{id}/capture", "holdNotActive",
                "post /holds/{id}/void", "holdNotActive",
                "post /reconciliations", "reconciliationRunning");

        ownExample.forEach((operation, example) -> {
            JsonNode conflict = operation(operation).at("/responses/409");
            JsonNode examples = conflict.at("/content/" + escape(OpenApiConfig.PROBLEM_JSON) + "/examples");
            assertThat(examples.has(example)).as(operation).isTrue();
            assertThat(examples.has(OpenApiConfig.EXAMPLE_IN_PROGRESS)).as(operation).isTrue();
            assertThat(conflict.get("description").asText()).as(operation).contains("Also:");
        });
    }

    @Test
    void successResponsesAreUnchangedAndReadsGetNoIdempotency409() {
        assertThat(operation("post /transfers").at("/responses/201").isMissingNode()).isFalse();
        assertThat(operation("get /accounts/{id}").at("/responses/409").isMissingNode()).isTrue();
        assertThat(operation("get /holds/{id}").at("/responses/409").isMissingNode()).isTrue();
    }

    @Test
    void everyOperationDocuments400And401And403And429AsProblemDetails() {
        List<String> all = allOperations();
        assertThat(all).hasSize(19);
        for (String operation : all) {
            for (String status : List.of("400", "401", "403", "429")) {
                JsonNode content = operation(operation).at("/responses/" + status + "/content/" + escape(OpenApiConfig.PROBLEM_JSON));
                assertThat(content.at("/schema/$ref").asText()).as(operation + " " + status)
                        .isEqualTo("#/components/schemas/ProblemDetail");
                assertThat(content.path("examples").size()).as(operation + " " + status).isPositive();
            }
            JsonNode unauthorized = examples(operation, "401");
            assertThat(unauthorized.at("/noApiKey/value/title").asText()).isEqualTo("Authentication required");
            assertThat(unauthorized.at("/invalidApiKey/value/title").asText()).isEqualTo("Invalid API key");
        }
        // Only operations with a body show the field-level validation example.
        assertThat(examples("post /transfers", "400").at("/validationFailed/value/errors/amount").asText())
                .isEqualTo("must be greater than 0");
        assertThat(examples("get /accounts/{id}", "400").has("validationFailed")).isFalse();
        assertThat(examples("get /accounts/{id}/statement", "400").at("/badCursor/value/title").asText())
                .isEqualTo("Invalid request");
    }

    @Test
    void notFoundAndBusinessRuleErrorsAreDocumentedExactlyWhereTheyCanHappen() {
        assertThat(operationsWith("404")).containsExactlyInAnyOrder(
                "post /transfers", "post /transfers/{entryId}/reversal",
                "post /holds", "post /holds/{id}/capture", "post /holds/{id}/void", "get /holds/{id}",
                "get /accounts/{id}", "get /accounts/{id}/balance", "get /accounts/{id}/statement",
                "get /accounts/{id}/notifications", "get /reconciliations/{id}",
                "get /admin/clients/{id}", "post /admin/clients/{id}/key-rotation",
                "post /admin/clients/{id}/deactivation", "post /admin/clients/{id}/activation");
        assertThat(operationsWith("422")).containsExactlyInAnyOrder(
                "post /transfers", "post /transfers/{entryId}/reversal", "post /holds", "post /holds/{id}/capture",
                "post /admin/clients/{id}/deactivation");

        for (String operation : operationsWith("404")) {
            examples(operation, "404").forEach(example ->
                    assertThat(example.at("/value/title").asText()).as(operation).isEqualTo("Resource not found"));
        }
        for (String operation : operationsWith("422")) {
            examples(operation, "422").forEach(example ->
                    assertThat(example.at("/value/title").asText()).as(operation).isEqualTo("Business rule violated"));
        }
        assertThat(examples("post /transfers", "422").has("insufficientFunds")).isTrue();
    }

    @Test
    void everyOperationStillDocumentsItsSuccessResponse() {
        for (String operation : allOperations()) {
            assertThat(operation(operation).path("responses").properties()).as(operation)
                    .anyMatch(response -> response.getKey().startsWith("2"));
        }
    }

    private List<String> allOperations() {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : paths.properties()) {
            for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
                found.add(method.getKey() + " " + path.getKey());
            }
        }
        return found;
    }

    private List<String> operationsWith(String status) {
        return allOperations().stream()
                .filter(operation -> !operation(operation).at("/responses/" + status).isMissingNode())
                .toList();
    }

    private JsonNode examples(String operation, String status) {
        return operation(operation).at("/responses/" + status + "/content/" + escape(OpenApiConfig.PROBLEM_JSON) + "/examples");
    }

    private List<String> operationsWithIdempotencyKey() {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : paths.properties()) {
            for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
                for (JsonNode parameter : method.getValue().path("parameters")) {
                    if ("header".equals(parameter.path("in").asText())
                            && OpenApiConfig.IDEMPOTENCY_HEADER.equals(parameter.path("name").asText())) {
                        found.add(method.getKey() + " " + path.getKey());
                    }
                }
            }
        }
        return found;
    }

    private JsonNode operation(String methodAndPath) {
        String[] parts = methodAndPath.split(" ", 2);
        return paths.path(parts[1]).path(parts[0]);
    }

    /** JSON Pointer escaping: "/" inside a key becomes "~1". */
    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
