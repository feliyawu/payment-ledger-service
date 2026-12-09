package io.ledger.dto;

import jakarta.validation.constraints.Positive;

/**
 * Optional body of {@code POST /holds/{id}/capture}.
 *
 * @param amount how much to capture, at most the held amount; omit to capture all of it. The rest
 *               goes back to the payer in the same journal entry.
 */
public record CaptureRequest(@Positive Long amount) {

    public static final CaptureRequest FULL = new CaptureRequest(null);
}
