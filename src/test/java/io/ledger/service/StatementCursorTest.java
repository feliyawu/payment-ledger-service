package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import io.ledger.exception.InvalidRequestException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatementCursorTest {

    @Test
    void roundTrips() {
        assertThat(StatementCursor.decode(StatementCursor.encode(12_345L))).isEqualTo(12_345L);
    }

    @Test
    void isOpaqueUrlSafeText() {
        assertThat(StatementCursor.encode(42L)).doesNotContain("42").matches("[A-Za-z0-9_-]+");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64 !", "djE6YWJj" /* v1:abc */, "MTI=" /* 12, no prefix */, "djE6LTU" /* v1:-5 */})
    void rejectsTamperedCursors(String cursor) {
        assertThatThrownBy(() -> StatementCursor.decode(cursor)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsUnknownVersion() {
        String v2 = Base64.getUrlEncoder().encodeToString("v2:12".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> StatementCursor.decode(v2)).isInstanceOf(InvalidRequestException.class);
    }
}
