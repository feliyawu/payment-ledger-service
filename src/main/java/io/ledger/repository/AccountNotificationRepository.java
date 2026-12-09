package io.ledger.repository;

import java.util.List;

import io.ledger.model.AccountNotification;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountNotificationRepository extends JpaRepository<AccountNotification, Long> {

    /** Newest first; the page size is the limit. Served by index (account_id, id DESC). */
    List<AccountNotification> findByAccountIdOrderByIdDesc(long accountId, Pageable page);
}
