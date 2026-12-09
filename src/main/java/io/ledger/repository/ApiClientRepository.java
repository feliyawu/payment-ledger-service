package io.ledger.repository;

import java.util.Optional;

import io.ledger.model.ApiClient;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ApiClientRepository extends JpaRepository<ApiClient, Long> {

    /** Lookup on every request; served by the UNIQUE index on key_hash. */
    Optional<ApiClient> findByKeyHashAndActiveTrue(String keyHash);

    /** Creates the bootstrap admin unless a client with this key already exists (safe on every start). */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO api_clients (name, role, key_hash)
            VALUES (:name, 'ADMIN', :keyHash)
            ON CONFLICT (key_hash) DO NOTHING
            """, nativeQuery = true)
    int insertAdminIfAbsent(@Param("name") String name, @Param("keyHash") String keyHash);
}
