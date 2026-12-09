package io.ledger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared PostgreSQL, Kafka and Redis containers for integration tests. Import it with
 * {@code @Import(TestcontainersConfiguration.class)}; {@code @ServiceConnection}
 * wires the datasource to the container, so no test credentials are needed.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * Bootstrap admin key for integration tests (ADR 0020). Every TestRestTemplate request sends it
     * unless the test sets its own X-API-Key header (an empty value means "send no key").
     */
    public static final String TEST_ADMIN_KEY = "lk_integration-tests-admin-key-not-a-real-secret";

    @Bean
    DynamicPropertyRegistrar bootstrapAdminKey() {
        return registry -> registry.add("ledger.security.bootstrap-admin-key", () -> TEST_ADMIN_KEY);
    }

    @Bean
    RestTemplateCustomizer sendTestAdminKey() {
        return restTemplate -> restTemplate.getInterceptors().add((request, body, execution) -> {
            if (!request.getHeaders().containsKey("X-API-Key")) {
                request.getHeaders().set("X-API-Key", TEST_ADMIN_KEY);
            }
            return execution.execute(request, body);
        });
    }

    // Same image as docker-compose.yml so tests match local runtime.
    static final DockerImageName POSTGRES_IMAGE = DockerImageName.parse("postgres:16-alpine");

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgresContainer() {
        return new PostgreSQLContainer<>(POSTGRES_IMAGE);
    }

    // GraalVM-native Kafka image: starts in about a second. Same version as docker-compose.yml.
    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.0"));
    }

    // name = "redis" tells Spring Boot which connection details this generic container provides.
    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);
    }
}
