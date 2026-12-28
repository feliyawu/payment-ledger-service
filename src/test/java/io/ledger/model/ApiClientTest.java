package io.ledger.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class ApiClientTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    @Test
    void rotationKeepsTheOldKeyValidForTheGracePeriod() {
        ApiClient client = new ApiClient("shop", ClientRole.CLIENT, "old");

        client.rotateKey("new", Duration.ofHours(24), NOW);

        assertThat(client.getKeyHash()).isEqualTo("new");
        assertThat(client.getPreviousKeyHash()).isEqualTo("old");
        assertThat(client.previousKeyValidUntil(NOW)).isEqualTo(NOW.plus(Duration.ofHours(24)));
        assertThat(client.previousKeyValidUntil(NOW.plus(Duration.ofHours(25)))).isNull();
    }

    @Test
    void zeroGraceRevokesTheOldKeyAtOnce() {
        ApiClient client = new ApiClient("shop", ClientRole.CLIENT, "old");

        client.rotateKey("new", Duration.ZERO, NOW);

        assertThat(client.previousKeyValidUntil(NOW)).isNull();   // "until NOW" is already over
    }

    @Test
    void rotatingAgainDropsTheEarlierPreviousKey() {
        ApiClient client = new ApiClient("shop", ClientRole.CLIENT, "first");
        client.rotateKey("second", Duration.ofHours(24), NOW);

        client.rotateKey("third", Duration.ofHours(1), NOW.plusSeconds(60));

        assertThat(client.getKeyHash()).isEqualTo("third");
        assertThat(client.getPreviousKeyHash()).isEqualTo("second");   // "first" is gone: at most two keys
    }

    @Test
    void negativeGraceIsRejected() {
        ApiClient client = new ApiClient("shop", ClientRole.CLIENT, "old");

        assertThatThrownBy(() -> client.rotateKey("new", Duration.ofSeconds(-1), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(client.getKeyHash()).isEqualTo("old");
    }

    @Test
    void deactivateAndActivate() {
        ApiClient client = new ApiClient("shop", ClientRole.CLIENT, "k");

        client.deactivate();
        assertThat(client.isActive()).isFalse();
        client.activate();
        assertThat(client.isActive()).isTrue();
    }
}
