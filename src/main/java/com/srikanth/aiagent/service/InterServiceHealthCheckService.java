package com.srikanth.aiagent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Periodically pings Render microservice health endpoints every 10 minutes (600,000 ms)
 * to prevent Render free-tier idle spin-down and cold starts across the ecosystem.
 */
@Service
public class InterServiceHealthCheckService {

    private static final Logger log = LoggerFactory.getLogger(InterServiceHealthCheckService.class);

    private final boolean enabled;
    private final String backendUrl;
    private final String authUrl;
    private final String emailUrl;
    private final String selfUrl;
    private final HttpClient httpClient;
    private final Map<String, String> peerStatuses = new ConcurrentHashMap<>();
    private final AtomicReference<String> lastCheckedTime = new AtomicReference<>("NEVER");

    public InterServiceHealthCheckService(
            @Value("${app.health-check.enabled:true}") boolean enabled,
            @Value("${app.services.backend-url:https://go-seek-backend.onrender.com}") String backendUrl,
            @Value("${app.services.auth-url:https://auth-service-v3f4.onrender.com}") String authUrl,
            @Value("${app.services.email-url:https://email-service-9yg3.onrender.com}") String emailUrl,
            @Value("${app.services.self-url:https://atonomous-agent.onrender.com}") String selfUrl) {
        this.enabled = enabled;
        this.backendUrl = backendUrl;
        this.authUrl = authUrl;
        this.emailUrl = emailUrl;
        this.selfUrl = selfUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * Executes every 10 minutes (600,000 ms) with an initial 15-second delay after startup.
     */
    @Scheduled(fixedRateString = "${app.health-check.interval-ms:600000}", initialDelay = 15000)
    public void keepServicesWarm() {
        if (!enabled) {
            return;
        }
        lastCheckedTime.set(Instant.now().toString());
        pingService("go-seek-backend", backendUrl);
        pingService("auth-service", authUrl);
        pingService("email-service", emailUrl);
        pingService("ai-ticket-agent", selfUrl);
    }

    void pingService(String serviceName, String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            peerStatuses.put(serviceName, "UNKNOWN");
            return;
        }
        String targetUrl = baseUrl.trim().replaceAll("/+$", "") + "/api/health";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .timeout(Duration.ofSeconds(25))
                    .header("User-Agent", "ai-ticket-agent-keepalive/1.0")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                peerStatuses.put(serviceName, "UP");
                log.info("[KeepAlive] {} is UP at {} (HTTP {})", serviceName, targetUrl, response.statusCode());
            } else {
                peerStatuses.put(serviceName, "DEGRADED");
                log.warn("[KeepAlive] {} at {} responded with HTTP {}", serviceName, targetUrl, response.statusCode());
            }
        } catch (Exception ex) {
            peerStatuses.put(serviceName, "DOWN");
            log.warn("[KeepAlive] Could not reach {} at {}: {}", serviceName, targetUrl, ex.getMessage());
        }
    }

    public Map<String, String> getPeerStatuses() {
        return new LinkedHashMap<>(peerStatuses);
    }

    public String getLastCheckedTime() {
        return lastCheckedTime.get();
    }
}
