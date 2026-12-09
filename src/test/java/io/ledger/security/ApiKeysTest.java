package io.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class ApiKeysTest {

    @Test
    void generatedKeysArePrefixedUrlSafeAndUnique() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            keys.add(ApiKeys.generate());
        }
        assertThat(keys).hasSize(1_000)
                .allSatisfy(key -> assertThat(key).startsWith("lk_").matches("lk_[A-Za-z0-9_-]{43}"));
    }

    @Test
    void hashIsDeterministicSha256HexAndNotTheKey() {
        String key = ApiKeys.generate();

        assertThat(ApiKeys.hash(key)).isEqualTo(ApiKeys.hash(key)).hasSize(64).matches("[0-9a-f]{64}")
                .doesNotContain(key.substring(3));
        assertThat(ApiKeys.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
