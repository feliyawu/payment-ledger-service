package io.ledger.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import io.ledger.exception.InvalidRequestException;

/**
 * Opaque pagination cursor for statements (ADR 0018). Today it wraps the last line id; clients
 * must treat it as an opaque string, so it can change later (e.g. to include a timestamp)
 * without breaking them. The "v1:" prefix makes such a change detectable.
 */
final class StatementCursor {

    private static final String PREFIX = "v1:";

    private StatementCursor() {
    }

    static String encode(long lineId) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((PREFIX + lineId).getBytes(StandardCharsets.UTF_8));
    }

    /** @return the line id to page before */
    static long decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!raw.startsWith(PREFIX)) {
                throw new InvalidRequestException("Unknown cursor format");
            }
            long lineId = Long.parseLong(raw.substring(PREFIX.length()));
            if (lineId <= 0) {
                throw new InvalidRequestException("Invalid cursor");
            }
            return lineId;
        } catch (IllegalArgumentException e) {   // bad Base64 or not a number
            throw new InvalidRequestException("Invalid cursor");
        }
    }
}
