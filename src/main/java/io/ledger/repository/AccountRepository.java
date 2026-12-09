package io.ledger.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import io.ledger.model.Account;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, Long> {

    /**
     * {@code SELECT ... FOR UPDATE}: blocks until no other transaction holds this row's lock,
     * then holds it until the current transaction ends. Requires an active transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") long id);

    /**
     * Which of these ids are HOLD accounts. Returns ids only, on purpose: loading Account entities
     * here would put them, unlocked, into the persistence context, and a later
     * {@link #findByIdForUpdate} in the same transaction would then return that stale object
     * (old balance) even though the row is locked. That is a lost update.
     */
    @Query("select a.id from Account a where a.id in :ids and a.type = io.ledger.model.AccountType.HOLD")
    List<Long> findHoldAccountIds(@Param("ids") Collection<Long> ids);

    /** Owner of an account, as a scalar projection (no entity loaded, same reason as above). */
    interface AccountOwner {
        Long getId();

        Long getOwnerClientId();
    }

    @Query("select a.id as id, a.ownerClientId as ownerClientId from Account a where a.id in :ids")
    List<AccountOwner> findOwners(@Param("ids") Collection<Long> ids);
}
