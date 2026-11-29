package io.ledger.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Spring Boot's KafkaAdmin creates this topic at startup if it does not exist yet. */
@Configuration(proxyBeanMethods = false)
public class KafkaTopicConfig {

    @Bean
    NewTopic ledgerEventsTopic(@Value("${ledger.outbox.topic:ledger.events}") String topic) {
        // 3 partitions: events with the same key (account id) always land in the same partition,
        // so they stay ordered; different accounts can be consumed in parallel.
        return TopicBuilder.name(topic).partitions(3).replicas(1).build();
    }
}
