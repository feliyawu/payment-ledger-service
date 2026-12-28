package io.ledger.dto;

import java.time.Duration;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of {@code POST /admin/clients/{id}/key-rotation}; optional.
 *
 * @param previousKeyValidFor how long the old key keeps working, ISO-8601 (e.g. {@code PT24H}).
 *                            Default 24 h, at most 7 days; {@code PT0S} revokes the old key at once.
 */
public record RotateKeyRequest(
        @Schema(type = "string", example = "PT24H", description = "ISO-8601 duration; default PT24H, max P7D, PT0S revokes the old key now")
        Duration previousKeyValidFor) {

    public static final Duration DEFAULT_GRACE = Duration.ofHours(24);
    public static final Duration MAX_GRACE = Duration.ofDays(7);
    public static final RotateKeyRequest DEFAULT = new RotateKeyRequest(null);

    public Duration graceOrDefault() {
        return previousKeyValidFor == null ? DEFAULT_GRACE : previousKeyValidFor;
    }
}
