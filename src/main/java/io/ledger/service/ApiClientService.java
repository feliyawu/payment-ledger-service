package io.ledger.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import io.ledger.dto.ClientResponse;
import io.ledger.dto.CreateClientRequest;
import io.ledger.dto.RotateKeyRequest;
import io.ledger.exception.InvalidClientOperationException;
import io.ledger.exception.InvalidRequestException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.ApiClient;
import io.ledger.model.Caller;
import io.ledger.model.ClientRole;
import io.ledger.repository.ApiClientRepository;
import io.ledger.security.ApiKeys;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, rotates and (de)activates API clients (ADR 0020, ADR 0022). Admin-only by URL rule in
 * SecurityConfig.
 */
@Service
public class ApiClientService {

    private static final Logger log = LoggerFactory.getLogger(ApiClientService.class);

    private final ApiClientRepository clients;

    public ApiClientService(ApiClientRepository clients) {
        this.clients = clients;
    }

    /** Generates a key, stores only its hash, and returns the plain key this one time. */
    @Transactional
    public ClientResponse create(CreateClientRequest request) {
        String apiKey = ApiKeys.generate();
        ApiClient client = clients.save(new ApiClient(request.name(), request.role(), ApiKeys.hash(apiKey)));
        return ClientResponse.of(client, Instant.now(), apiKey);
    }

    @Transactional(readOnly = true)
    public List<ClientResponse> list() {
        Instant now = Instant.now();
        return clients.findAllByOrderByIdAsc().stream().map(c -> ClientResponse.of(c, now, null)).toList();
    }

    @Transactional(readOnly = true)
    public ClientResponse get(long id) {
        return ClientResponse.of(find(id), Instant.now(), null);
    }

    /**
     * Gives the client a new key and returns it this one time. The old key keeps working for the
     * grace period, so the client can switch without downtime.
     */
    @Transactional
    public ClientResponse rotateKey(Caller caller, long id, RotateKeyRequest request) {
        Duration grace = request.graceOrDefault();
        if (grace.isNegative() || grace.compareTo(RotateKeyRequest.MAX_GRACE) > 0) {
            throw new InvalidRequestException("previousKeyValidFor must be between PT0S and " + RotateKeyRequest.MAX_GRACE);
        }
        ApiClient client = clients.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException("API client", id));
        String apiKey = ApiKeys.generate();
        Instant now = Instant.now();
        client.rotateKey(ApiKeys.hash(apiKey), grace, now);
        log.info("API client {} key rotated by client {}; previous key valid for {}", id, caller.clientId(), grace);
        return ClientResponse.of(client, now, apiKey);
    }

    /**
     * Every key of the client stops working on its next request. Refused for the caller's own
     * client and for the last active admin, so the ledger always keeps someone who can manage it.
     */
    @Transactional
    public ClientResponse deactivate(Caller caller, long id) {
        if (caller.clientId() == id) {
            throw new InvalidClientOperationException("You cannot deactivate the client whose key you are using");
        }
        // Lock the admins before the target, always in this order: no deadlock between two callers,
        // and the count below cannot change until this transaction ends.
        List<ApiClient> activeAdmins = clients.lockActiveAdmins();
        ApiClient client = clients.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException("API client", id));
        if (client.isActive() && client.getRole() == ClientRole.ADMIN && activeAdmins.size() <= 1) {
            throw new InvalidClientOperationException("API client " + id + " is the last active admin");
        }
        client.deactivate();
        log.info("API client {} deactivated by client {}", id, caller.clientId());
        return ClientResponse.of(client, Instant.now(), null);
    }

    @Transactional
    public ClientResponse activate(Caller caller, long id) {
        ApiClient client = clients.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException("API client", id));
        client.activate();
        log.info("API client {} activated by client {}", id, caller.clientId());
        return ClientResponse.of(client, Instant.now(), null);
    }

    private ApiClient find(long id) {
        return clients.findById(id).orElseThrow(() -> new NotFoundException("API client", id));
    }
}
