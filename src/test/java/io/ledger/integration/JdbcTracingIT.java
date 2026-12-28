package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;

/**
 * JDBC spans (datasource-micrometer): taking a connection and every query show up as children of
 * the request's trace, and no SQL parameter value (account ids, amounts) is recorded.
 * Sampling is 1.0 only in this test; spans go to an in-memory exporter instead of OTLP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.tracing.sampling.probability=1.0",
        "management.otlp.tracing.export.enabled=false"})
@Import({TestcontainersConfiguration.class, JdbcTracingIT.InMemorySpans.class})
class JdbcTracingIT {

    private static final AttributeKey<String> QUERY = AttributeKey.stringKey("jdbc.query[0]");
    private static final long AMOUNT = 4_321;   // distinctive, so a leak is easy to spot

    @TestConfiguration(proxyBeanMethods = false)
    static class InMemorySpans {
        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }
    }

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private InMemorySpanExporter exporter;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void transferTraceShowsConnectionAndQueriesUnderTheHttpSpan() {
        List<SpanData> trace = traceOfOneTransfer();
        SpanData server = serverSpan(trace);
        List<SpanData> jdbc = trace.stream().filter(JdbcTracingIT::isJdbc).toList();

        assertThat(jdbc).extracting(SpanData::getName).contains("connection", "query");
        // A connection span lasts as long as the request holds the connection; the "acquired" event
        // marks the end of the wait for the pool (what to look at when the pool runs out).
        assertThat(jdbc).filteredOn(span -> span.getName().equals("connection"))
                .allSatisfy(span -> assertThat(span.getEvents()).extracting(EventData::getName).contains("acquired"));
        assertThat(jdbc).allSatisfy(span -> assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT));

        // Every JDBC span hangs (through Spring Security's spans) under the HTTP request.
        Map<String, SpanData> byId = trace.stream().collect(Collectors.toMap(SpanData::getSpanId, Function.identity()));
        assertThat(jdbc).allSatisfy(span -> assertThat(ancestors(span, byId)).contains(server.getSpanId()));

        // The steps of a transfer are visible: in-flight check, key claim, both account locks, the lines.
        List<String> queries = jdbc.stream().map(span -> span.getAttributes().get(QUERY))
                .filter(q -> q != null).map(String::toLowerCase).toList();
        assertThat(queries).anyMatch(q -> q.contains("pg_try_advisory_xact_lock"));
        assertThat(queries).anyMatch(q -> q.startsWith("insert into idempotency_keys"));
        assertThat(queries).filteredOn(q -> q.contains("from accounts") && q.contains("for no key update")).hasSize(2);
        assertThat(queries).filteredOn(q -> q.startsWith("insert into ledger_lines")).hasSize(2);
    }

    @Test
    void noSqlParameterValueIsRecorded() {
        List<SpanData> trace = traceOfOneTransfer();

        for (SpanData span : trace) {
            span.getAttributes().forEach((key, value) -> {
                assertThat(key.getKey()).as(span.getName()).doesNotContain("param");
                assertThat(String.valueOf(value)).as(span.getName() + " " + key.getKey())
                        .doesNotContain(String.valueOf(AMOUNT));
            });
        }
        // Statements are recorded with placeholders, not values.
        assertThat(trace).filteredOn(span -> "query".equals(span.getName()))
                .extracting(span -> span.getAttributes().get(QUERY))
                .anyMatch(q -> q != null && q.contains("?"));
    }

    /** Sends one transfer and returns every span of its trace. */
    private List<SpanData> traceOfOneTransfer() {
        long alice = support.fundedCustomer(10_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        exporter.reset();

        assertThat(support.transfer(alice, bob, AMOUNT).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Spans are exported in batches, a moment after the request ends.
        await().atMost(Duration.ofSeconds(15)).until(() -> findServerSpan(exporter.getFinishedSpanItems()).isPresent());
        String traceId = findServerSpan(exporter.getFinishedSpanItems()).orElseThrow().getTraceId();
        return exporter.getFinishedSpanItems().stream().filter(span -> span.getTraceId().equals(traceId)).toList();
    }

    private static SpanData serverSpan(List<SpanData> trace) {
        return findServerSpan(trace).orElseThrow();
    }

    private static Optional<SpanData> findServerSpan(List<SpanData> spans) {
        return spans.stream()
                .filter(span -> span.getKind() == SpanKind.SERVER && span.getName().equals("http post /transfers"))
                .findFirst();
    }

    private static boolean isJdbc(SpanData span) {
        return span.getName().equals("connection") || span.getName().equals("query");
    }

    private static List<String> ancestors(SpanData span, Map<String, SpanData> byId) {
        List<String> ids = new ArrayList<>();
        SpanData current = span;
        while (current != null && current.getParentSpanContext().isValid()) {
            ids.add(current.getParentSpanId());
            current = byId.get(current.getParentSpanId());
        }
        return ids;
    }
}
