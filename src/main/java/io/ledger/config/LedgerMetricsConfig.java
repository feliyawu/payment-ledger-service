package io.ledger.config;

import io.ledger.repository.OutboxEventRepository;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Business gauges read on every Prometheus scrape (ADR 0012). */
@Configuration(proxyBeanMethods = false)
public class LedgerMetricsConfig {

    /**
     * Unpublished outbox rows. Should hover near 0; a steady climb means Kafka is down or the
     * publisher is stuck, which is the first thing to alert on for the outbox.
     * Cheap: served by the partial index on unpublished rows.
     */
    @Bean
    MeterBinder outboxPendingGauge(OutboxEventRepository outbox) {
        return registry -> Gauge.builder("ledger.outbox.pending", outbox, OutboxEventRepository::countByPublishedAtIsNull)
                .description("Outbox events not yet published to Kafka")
                .register(registry);
    }
}
