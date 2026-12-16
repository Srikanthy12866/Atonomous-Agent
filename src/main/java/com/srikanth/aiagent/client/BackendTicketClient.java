package com.srikanth.aiagent.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Authenticated HTTP client for reading canonical ticket context and updating approved statuses
 * in go-seek-backend without direct database coupling.
 */
@Component
public class BackendTicketClient {

    private static final Logger log = LoggerFactory.getLogger(BackendTicketClient.class);

    private final RestClient restClient;
    private final String internalServiceKey;

    public BackendTicketClient(
            @Value("${app.services.backend-url:https://go-seek-backend.onrender.com}") String backendUrl,
            @Value("${app.services.internal-key:}") String internalServiceKey) {
        this.internalServiceKey = internalServiceKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(6000);
        factory.setReadTimeout(12000);
        this.restClient = RestClient.builder()
                .baseUrl(backendUrl.replaceAll("/+$", ""))
                .requestFactory(factory)
                .build();
    }

    public Optional<Map<String, Object>> fetchTicketByCode(String ticketCode, String bearerToken) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return Optional.empty();
        }
        if (internalServiceKey != null && !internalServiceKey.isBlank()) {
            try {
                Map<String, Object> body = restClient.get()
                        .uri("/api/internal/tickets/code/{code}", ticketCode.trim())
                        .header("X-Internal-Service-Key", internalServiceKey.trim())
                        .retrieve()
                        .body(new ParameterizedTypeReference<>() {});
                if (body != null) {
                    return Optional.of(body);
                }
            } catch (Exception ex) {
                log.debug("Internal ticket lookup fallback for code={}: {}", ticketCode, ex.getMessage());
            }
        }
        try {
            var spec = restClient.get().uri("/api/tickets/{code}", ticketCode.trim());
            applyAuth(spec, bearerToken);
            Map<String, Object> body = spec.retrieve().body(new ParameterizedTypeReference<>() {});
            return Optional.ofNullable(body);
        } catch (Exception ex) {
            log.debug("Canonical ticket lookup failed for code={}: {}", ticketCode, ex.getMessage());
            return Optional.empty();
        }
    }

    public List<Map<String, Object>> fetchSimilarTickets(String appSource, String bearerToken) {
        try {
            String uri = (appSource != null && !appSource.isBlank())
                    ? "/api/tickets/admin/all?source=" + appSource.trim()
                    : "/api/tickets/admin/all";
            var spec = restClient.get().uri(uri);
            applyAuth(spec, bearerToken);
            List<Map<String, Object>> list = spec.retrieve().body(new ParameterizedTypeReference<>() {});
            return list != null ? list : List.of();
        } catch (Exception ex) {
            log.debug("Similar ticket lookup unavailable: {}", ex.getMessage());
            return List.of();
        }
    }

    public boolean updateTicketStatus(Long ticketId, String status, String resolvedVersion, String bearerToken) {
        if (ticketId == null || status == null || status.isBlank()) {
            return false;
        }
        var payload = (resolvedVersion != null && !resolvedVersion.isBlank())
                ? Map.of("status", status, "resolvedVersion", resolvedVersion)
                : Map.of("status", status);

        if (internalServiceKey != null && !internalServiceKey.isBlank()) {
            try {
                restClient.patch()
                        .uri("/api/internal/tickets/{id}/status", ticketId)
                        .header("X-Internal-Service-Key", internalServiceKey.trim())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                return true;
            } catch (Exception ex) {
                log.debug("Internal ticket status update fallback for id={}: {}", ticketId, ex.getMessage());
            }
        }
        try {
            var spec = restClient.patch()
                    .uri("/api/tickets/{id}/status", ticketId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload);
            applyAuth(spec, bearerToken);
            spec.retrieve().toBodilessEntity();
            return true;
        } catch (Exception ex) {
            log.warn("Failed to update ticketId={} status={} in go-seek-backend: {}", ticketId, status, ex.getMessage());
            return false;
        }
    }

    private <S extends RestClient.RequestHeadersSpec<?>> void applyAuth(S spec, String bearerToken) {
        if (bearerToken != null && !bearerToken.isBlank()) {
            spec.header("Authorization", bearerToken.startsWith("Bearer ") ? bearerToken : "Bearer " + bearerToken);
        }
        if (internalServiceKey != null && !internalServiceKey.isBlank()) {
            spec.header("X-Internal-Service-Key", internalServiceKey.trim());
        }
    }
}
