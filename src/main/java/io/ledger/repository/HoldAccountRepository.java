package io.ledger.repository;

import io.ledger.model.HoldAccount;

import org.springframework.data.jpa.repository.JpaRepository;

/** Keyed by the payer's account id. */
public interface HoldAccountRepository extends JpaRepository<HoldAccount, Long> {
}
