package io.ledger.model;

import java.io.Serializable;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One claimed Idempotency-Key and, once the request has finished, the response to replay.
 * Rows are created by {@code IdempotencyRecordRepository#insertIfAbsent}, never by {@code save}.
 */
@Entity
@Table(name = "idempotency_keys")
@IdClass(IdempotencyRecord.Key.class)
public class IdempotencyRecord {

    /** Primary key: keys are scoped per API client (ADR 0020). */
    public record Key(long clientId, String key) implements Serializable {
    }

    @Id
    @Column(name = "client_id")
    private long clientId;

    @Id
    @Column(name = "idempotency_key", length = 255)
    private String key;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "request_hash", nullable = false, length = 64, updatable = false)
    private String requestHash;

    @Column(name = "response_status")
    private Integer responseStatus;

    @Column(name = "response_body", columnDefinition = "text")
    private String responseBody;

    @Column(name = "response_location", length = 2048)
    private String responseLocation;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected IdempotencyRecord() {
        // for JPA
    }

    public long getClientId() {
        return clientId;
    }

    public String getKey() {
        return key;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Stores the response of the first request so duplicates can replay it. */
    public void complete(IdempotentResponse response) {
        this.responseStatus = response.status();
        this.responseBody = response.storedBody();
        this.responseLocation = response.location();
    }

    /** The stored response, marked as a replay. */
    public IdempotentResponse toReplay() {
        if (responseStatus == null) {
            // Cannot happen: a row is claimed and completed in one transaction, so other
            // transactions only ever see completed rows.
            throw new IllegalStateException("Idempotency key " + key + " has no stored response");
        }
        return new IdempotentResponse(responseStatus, responseBody, responseLocation, true);
    }
}
