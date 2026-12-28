package io.ledger.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A caller of the API. Only the SHA-256 hash of its key is stored (ADR 0020). After a rotation the
 * previous key stays valid until {@code previousKeyExpiresAt} (ADR 0022).
 */
@Entity
@Table(name = "api_clients")
public class ApiClient {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ClientRole role;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "key_hash", nullable = false, length = 64)
    private String keyHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "previous_key_hash", length = 64)
    private String previousKeyHash;

    @Column(name = "previous_key_expires_at")
    private Instant previousKeyExpiresAt;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ApiClient() {
        // for JPA
    }

    public ApiClient(String name, ClientRole role, String keyHash) {
        this.name = Objects.requireNonNull(name, "name");
        this.role = Objects.requireNonNull(role, "role");
        this.keyHash = Objects.requireNonNull(keyHash, "keyHash");
        this.active = true;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public ClientRole getRole() {
        return role;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getPreviousKeyHash() {
        return previousKeyHash;
    }

    public Instant getPreviousKeyExpiresAt() {
        return previousKeyExpiresAt;
    }

    /**
     * Replaces the key. The current key becomes the previous one and keeps working for
     * {@code previousKeyValidFor} (zero revokes it at once). A previous key from an earlier rotation
     * is dropped: at most two keys are valid at a time.
     */
    public void rotateKey(String newKeyHash, Duration previousKeyValidFor, Instant now) {
        Objects.requireNonNull(newKeyHash, "newKeyHash");
        if (previousKeyValidFor.isNegative()) {
            throw new IllegalArgumentException("previousKeyValidFor must not be negative");
        }
        this.previousKeyHash = this.keyHash;
        this.previousKeyExpiresAt = now.plus(previousKeyValidFor);
        this.keyHash = newKeyHash;
    }

    /** When the previous key stops working, or {@code null} if no previous key is valid at {@code now}. */
    public Instant previousKeyValidUntil(Instant now) {
        return previousKeyExpiresAt != null && previousKeyExpiresAt.isAfter(now) ? previousKeyExpiresAt : null;
    }

    /** Every key of this client stops working on its next request. */
    public void deactivate() {
        this.active = false;
    }

    public void activate() {
        this.active = true;
    }

    public Caller toCaller() {
        return new Caller(id, role);
    }
}
