package com.srikanth.aiagent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Triggers deployment hooks (when configured; GitHub push to main also triggers Render auto-deploy
 * and GitHub Actions Pages deploy automatically) and verifies that the target live service / site
 * and CI/CD deployment workflow are healthy after merging to main.
 */
@Service
public class DeploymentVerificationService {

    private static final Logger log = LoggerFactory.getLogger(DeploymentVerificationService.class);

    public record DeploymentResult(
            boolean healthy,
            String status, // DEPLOYED_VERIFIED, DEPLOY_FAILED
            String detail
    ) {}

    private final PullRequestAdapter pullRequestAdapter;
    private final RestClient httpClient;
    private final Map<String, String> healthUrls;
    private final Map<String, String> deployHooks;
    private final long deployVerifyTimeoutMs;

    public DeploymentVerificationService(
            PullRequestAdapter pullRequestAdapter,
            @Value("${app.services.frontend-url:https://srikanthy12866.github.io/srikanthy/}") String frontendUrl,
            @Value("${app.services.backend-url:https://go-seek-backend.onrender.com}") String backendUrl,
            @Value("${app.services.auth-url:https://auth-service-v3f4.onrender.com}") String authUrl,
            @Value("${app.services.email-url:https://email-service-9yg3.onrender.com}") String emailUrl,
            @Value("${app.services.self-url:https://atonomous-agent.onrender.com}") String selfUrl,
            @Value("${app.deploy.hook.backend:}") String backendDeployHook,
            @Value("${app.deploy.hook.auth:}") String authDeployHook,
            @Value("${app.deploy.hook.email:}") String emailDeployHook,
            @Value("${app.deploy.hook.agent:}") String agentDeployHook,
            @Value("${app.deploy.verify-timeout-ms:90000}") long deployVerifyTimeoutMs) {
        this.pullRequestAdapter = pullRequestAdapter;
        this.deployVerifyTimeoutMs = deployVerifyTimeoutMs;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(8000);
        factory.setReadTimeout(12000);
        this.httpClient = RestClient.builder().requestFactory(factory).build();

        this.healthUrls = Map.of(
                "srikanthy", frontendUrl.trim(),
                "go-seek-backend", backendUrl.trim().replaceAll("/+$", "") + "/health",
                "auth-service", authUrl.trim().replaceAll("/+$", "") + "/api/auth/health",
                "email-service", emailUrl.trim().replaceAll("/+$", "") + "/api/health",
                "Atonomous-Agent", selfUrl.trim().replaceAll("/+$", "") + "/api/health",
                "ai-ticket-agent", selfUrl.trim().replaceAll("/+$", "") + "/api/health"
        );
        this.deployHooks = Map.of(
                "go-seek-backend", backendDeployHook == null ? "" : backendDeployHook.trim(),
                "auth-service", authDeployHook == null ? "" : authDeployHook.trim(),
                "email-service", emailDeployHook == null ? "" : emailDeployHook.trim(),
                "Atonomous-Agent", agentDeployHook == null ? "" : agentDeployHook.trim()
        );
    }

    public DeploymentResult triggerAndVerifyDeployment(
            String repositoryName,
            String mergeCommitSha,
            Consumer<String> progress) {
        String repo = repositoryName == null ? "" : repositoryName.trim();

        // 1. Trigger explicit Render deploy hook if configured (otherwise GitHub main push auto-triggers Render/Pages)
        String hook = deployHooks.getOrDefault(repo, "");
        if (!hook.isBlank()) {
            try {
                httpClient.post().uri(hook).retrieve().toBodilessEntity();
                progress.accept("Triggered Render deploy hook for " + repo + ".");
            } catch (Exception ex) {
                log.warn("Deploy hook call failed for {}: {}", repo, ex.getMessage());
                progress.accept("Render deploy hook warning for " + repo + " (relying on GitHub main auto-deploy).");
            }
        } else {
            progress.accept("Merged to main on GitHub; auto-deployment triggered for " + repo + ".");
        }

        // 2. Check GitHub Actions deployment/CI workflow on main commit (e.g., GitHub Pages deploy for srikanthy)
        PullRequestAdapter.CiCheckResult ci = pullRequestAdapter.awaitCommitWorkflowChecks(
                repo, mergeCommitSha, Math.min(deployVerifyTimeoutMs, 75_000L));
        if ("FAIL".equals(ci.status())) {
            return new DeploymentResult(false, "DEPLOY_FAILED",
                    "Main branch deployment/CI workflow failed for " + repo + ": " + ci.summary());
        }
        if ("PASS".equals(ci.status())) {
            progress.accept("GitHub Actions main workflow succeeded for " + repo + " (" + ci.summary() + ").");
        } else if ("PENDING".equals(ci.status())) {
            progress.accept("GitHub Actions main workflow in progress for " + repo + " (" + ci.summary() + "); verifying live endpoint health.");
        }

        // 3. Poll live deployed endpoint health
        String healthUrl = healthUrls.get(repo);
        if (healthUrl == null || healthUrl.isBlank()) {
            return new DeploymentResult(true, "DEPLOYED_VERIFIED",
                    "Merged to main (" + ci.status() + "); no HTTP health endpoint registered for " + repo + ".");
        }

        long deadline = System.currentTimeMillis() + Math.min(deployVerifyTimeoutMs, 45_000L);
        String lastErr = "unreachable";
        while (System.currentTimeMillis() <= deadline) {
            try {
                var resp = httpClient.get().uri(healthUrl).retrieve().toEntity(String.class);
                int code = resp.getStatusCode().value();
                if (code >= 200 && code < 400) {
                    String detail = "Live deployment verified at " + healthUrl + " (HTTP " + code + "; CI=" + ci.status() + ").";
                    progress.accept(detail);
                    return new DeploymentResult(true, "DEPLOYED_VERIFIED", detail);
                }
                lastErr = "HTTP " + code;
            } catch (Exception ex) {
                lastErr = ex.getMessage();
            }
            if (System.currentTimeMillis() + 5_000L > deadline) {
                break;
            }
            try {
                Thread.sleep(5_000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return new DeploymentResult(false, "DEPLOY_FAILED",
                "Live endpoint check failed at " + healthUrl + ": " + lastErr);
    }
}
