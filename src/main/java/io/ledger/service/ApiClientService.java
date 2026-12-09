package io.ledger.service;

import io.ledger.dto.ClientResponse;
import io.ledger.dto.CreateClientRequest;
import io.ledger.model.ApiClient;
import io.ledger.repository.ApiClientRepository;
import io.ledger.security.ApiKeys;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates API clients (ADR 0020). Admin-only by URL rule in SecurityConfig. */
@Service
public class ApiClientService {

    private final ApiClientRepository clients;

    public ApiClientService(ApiClientRepository clients) {
        this.clients = clients;
    }

    /** Generates a key, stores only its hash, and returns the plain key this one time. */
    @Transactional
    public ClientResponse create(CreateClientRequest request) {
        String apiKey = ApiKeys.generate();
        ApiClient client = clients.save(new ApiClient(request.name(), request.role(), ApiKeys.hash(apiKey)));
        return new ClientResponse(client.getId(), client.getName(), client.getRole(), client.getCreatedAt(), apiKey);
    }
}
