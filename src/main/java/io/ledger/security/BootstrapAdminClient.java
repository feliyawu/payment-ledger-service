package io.ledger.security;

import io.ledger.repository.ApiClientRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Creates the first ADMIN client from {@code ledger.security.bootstrap-admin-key} (env
 * {@code LEDGER_ADMIN_API_KEY}), so a fresh install can create further clients through the API.
 *
 * <p>Only when no active ADMIN exists (ADR 0022): on the first start, or as break-glass recovery
 * after every admin was deactivated. While an admin exists the variable is ignored, so rotating the
 * bootstrap admin's key through the API is not undone by the next restart. Safe on several
 * instances starting at once: the insert is also "if absent" on the key hash.
 */
@Component
public class BootstrapAdminClient implements ApplicationRunner {

    static final int MIN_KEY_LENGTH = 32;

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminClient.class);

    private final ApiClientRepository clients;
    private final String adminKey;

    public BootstrapAdminClient(ApiClientRepository clients,
                                @Value("${ledger.security.bootstrap-admin-key:}") String adminKey) {
        this.clients = clients;
        this.adminKey = adminKey == null ? "" : adminKey.strip();
        if (!this.adminKey.isEmpty() && this.adminKey.length() < MIN_KEY_LENGTH) {
            // Fail fast: a short admin key is a weak password to the whole ledger.
            throw new IllegalStateException("ledger.security.bootstrap-admin-key must be at least "
                    + MIN_KEY_LENGTH + " characters");
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        if (adminKey.isEmpty()) {
            log.warn("No bootstrap admin key configured (LEDGER_ADMIN_API_KEY); only existing clients can log in");
            return;
        }
        if (clients.insertAdminIfNoneActive("bootstrap-admin", ApiKeys.hash(adminKey)) == 1) {
            log.info("Created the bootstrap admin client");
        } else {
            log.debug("An active admin client exists; LEDGER_ADMIN_API_KEY is not used");
        }
    }
}
