package io.ledger.model;

/**
 * The authenticated API client behind the current request (ADR 0020). Controllers receive it from
 * Spring Security and pass it explicitly to services, which decide what it may do.
 */
public record Caller(long clientId, ClientRole role) {

    public boolean isAdmin() {
        return role == ClientRole.ADMIN;
    }

    /** Does this caller own an account with this owner? Accounts without an owner belong to admins. */
    public boolean owns(Long ownerClientId) {
        return ownerClientId != null && ownerClientId == clientId;
    }
}
