package com.srikanth.aiagent.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Authenticated HTTP client for dispatching resolution & approval notifications via email-service.
 */
@Component
public class EmailNotificationClient {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationClient.class);

    private final RestClient restClient;
    private final String internalServiceKey;

    public EmailNotificationClient(
            @Value("${app.services.email-url:https://email-service-9yg3.onrender.com}") String emailUrl,
            @Value("${app.services.internal-key:}") String internalServiceKey) {
        this.internalServiceKey = internalServiceKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(8000);
        this.restClient = RestClient.builder()
                .baseUrl(emailUrl.replaceAll("/+$", ""))
                .requestFactory(factory)
                .build();
    }

    public boolean sendNotification(String toEmail, String subject, String body, String referenceId) {
        if (toEmail == null || toEmail.isBlank() || internalServiceKey == null || internalServiceKey.isBlank()) {
            return false;
        }
        try {
            Map<String, Object> payload = Map.of(
                    "to", List.of(toEmail.trim()),
                    "subject", subject,
                    "body", body,
                    "html", false,
                    "category", "AI_TICKET_RESOLUTION",
                    "referenceId", referenceId == null ? "" : referenceId
            );
            restClient.post()
                    .uri("/api/email/internal/send")
                    .header("X-Internal-Service-Key", internalServiceKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception ex) {
            log.warn("Email notification dispatch failed for ref={}: {}", referenceId, ex.getMessage());
            return false;
        }
    }
}
