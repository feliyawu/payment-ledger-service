package io.ledger.config;

import io.ledger.exception.InvalidEventException;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * What happens when a listener throws (ADR 0017). Spring Boot plugs this error handler into the
 * auto-configured {@code @KafkaListener} container factory.
 *
 * <ul>
 *   <li>Temporary failure (e.g. database briefly down): retry the same record, 3 attempts in total.</li>
 *   <li>{@link InvalidEventException} (broken message): retrying cannot help, go straight to the DLT.</li>
 *   <li>Still failing after the retries: publish the record to {@code <topic>.DLT} and move on, so one
 *       bad record does not block its partition forever.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class KafkaConsumerConfig {

    public static final String DLT_SUFFIX = ".DLT";

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerConfig.class);

    @Bean
    DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<String, String> kafka,
            MeterRegistry meterRegistry,
            @Value("${ledger.notifications.retry.attempts:3}") int attempts,
            @Value("${ledger.notifications.retry.interval-ms:1000}") long intervalMs) {
        // Same partition number in the DLT, so the DLT topic needs as many partitions as the source.
        DeadLetterPublishingRecoverer deadLetter = new DeadLetterPublishingRecoverer(kafka,
                (record, ex) -> new TopicPartition(record.topic() + DLT_SUFFIX, record.partition()));
        Counter deadLettered = Counter.builder("ledger.notifications.dead.lettered")
                .description("Kafka records the consumer gave up on and sent to the dead letter topic")
                .register(meterRegistry);

        ConsumerRecordRecoverer recoverer = (record, ex) -> {
            log.error("Giving up on {}-{}@{}, sending it to the DLT: {}",
                    record.topic(), record.partition(), record.offset(), ex.toString());
            deadLetter.accept(record, ex);
            deadLettered.increment();
        };

        // FixedBackOff counts RETRIES, so attempts - 1 (the first try is not a retry).
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(intervalMs, attempts - 1L));
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }
}
