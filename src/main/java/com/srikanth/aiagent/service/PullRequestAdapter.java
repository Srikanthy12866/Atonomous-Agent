package com.srikanth.aiagent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GitHub REST API adapter for:
 * 1. Opening Pull Requests for ticket branches
 * 2. Checking GitHub Actions CI runs on branch or merged main commits
 * 3. Merging approved Pull Requests into main after explicit Administrator approval
 */
@Service
public class PullRequestAdapter {

    private static final Logger log = LoggerFactory.getLogger(PullRequestAdapter.class);

    public record PullRequestResult(
            boolean pullRequestCreated,
            String pullRequestUrl,
            String status,
            String message
    ) {}

    public record PullRequestDetails(
            boolean pullRequestCreated,
            Integer pullNumber,
            String pullRequestUrl,
            String status,
            String message
    ) {}

    public record MergeResult(
            boolean merged,
            String mergeCommitSha,
            String status,
            String message
    ) {}

    public record CiCheckResult(
            String status, // PASS, FAIL, PENDING, NO_WORKFLOW
            String summary,
            String htmlUrl
    ) {}

    private final String githubToken;
    private final String githubOwner;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public PullRequestAdapter(
            @Value("${app.git.github-token:}") String githubToken,
            @Value("${app.git.github-owner:Srikanthy12866}") String githubOwner,
            ObjectMapper objectMapper) {
        this.githubToken = githubToken;
        this.githubOwner = githubOwner;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(6000);
        factory.setReadTimeout(15000);
        this.restClient = RestClient.builder()
                .baseUrl("https://api.github.com")
                .requestFactory(factory)
                .build();
    }

    public boolean isGitHubConfigured() {
        return githubToken != null && !githubToken.isBlank()
                && githubOwner != null && !githubOwner.isBlank();
    }

    public PullRequestResult createOrRecordLocalArtifact(
            String repositoryName,
            String branchName,
            String title,
            String body,
            boolean branchPushed) {
        PullRequestDetails d = openPullRequest(repositoryName, branchName, "main", title, body, branchPushed);
        return new PullRequestResult(d.pullRequestCreated(), d.pullRequestUrl(), d.status(), d.message());
    }

    public PullRequestDetails openPullRequest(
            String repositoryName,
            String branchName,
            String baseBranch,
            String title,
            String body,
            boolean branchPushed) {
        if (!isGitHubConfigured() || !branchPushed || repositoryName == null || repositoryName.isBlank()) {
            return new PullRequestDetails(
                    false,
                    null,
                    null,
                    "LOCAL_PATCH_ONLY",
                    "GitHub PR creation is not configured or branch was not pushed; safe local patch artifact recorded."
            );
        }

        String effectiveBase = (baseBranch == null || baseBranch.isBlank()) ? "main" : baseBranch.trim();
        try {
            String response = restClient.post()
                    .uri("/repos/{owner}/{repo}/pulls", githubOwner.trim(), repositoryName.trim())
                    .header("Authorization", "Bearer " + githubToken.trim())
                    .header("Accept", "application/vnd.github+json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "title", title,
                            "head", branchName,
                            "base", effectiveBase,
                            "body", body == null ? "Automated AI-proposed fix awaiting Admin approval." : body
                    ))
                    .retrieve()
                    .body(String.class);

            JsonNode json = objectMapper.readTree(response);
            String htmlUrl = json.path("html_url").asText(null);
            Integer number = json.hasNonNull("number") ? json.path("number").asInt() : null;
            if (htmlUrl != null && !htmlUrl.isBlank()) {
                return new PullRequestDetails(true, number, htmlUrl, "OPEN", "Pull request #" + number + " created on GitHub.");
            }
            return new PullRequestDetails(false, null, null, "PR_CREATION_FAILED", "GitHub response did not include html_url.");
        } catch (Exception ex) {
            log.warn("GitHub PR creation failed for repo={} branch={}: {}", repositoryName, branchName, ex.getMessage());
            return new PullRequestDetails(false, null, null, "PR_CREATION_FAILED", "GitHub PR error: " + ex.getMessage());
        }
    }

    /**
     * Merges an Admin-approved PR (or branch) into main via GitHub REST API.
     */
    public MergeResult mergePullRequest(
            String repositoryName,
            Integer pullNumber,
            String branchName,
            String baseBranch,
            String commitTitle) {
        if (!isGitHubConfigured()) {
            return new MergeResult(false, null, "GITHUB_NOT_CONFIGURED", "GITHUB_TOKEN is not configured.");
        }
        String effectiveBase = (baseBranch == null || baseBranch.isBlank()) ? "main" : baseBranch.trim();
        try {
            if (pullNumber != null && pullNumber > 0) {
                Map<String, Object> payload = new LinkedHashMap<>();
                if (commitTitle != null && !commitTitle.isBlank()) {
                    payload.put("commit_title", commitTitle);
                }
                payload.put("merge_method", "squash");

                String raw = restClient.put()
                        .uri("/repos/{owner}/{repo}/pulls/{num}/merge", githubOwner.trim(), repositoryName.trim(), pullNumber)
                        .header("Authorization", "Bearer " + githubToken.trim())
                        .header("Accept", "application/vnd.github+json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(String.class);
                JsonNode json = objectMapper.readTree(raw);
                boolean merged = json.path("merged").asBoolean(false);
                String sha = json.path("sha").asText(null);
                String msg = json.path("message").asText("Merged PR #" + pullNumber);
                if (merged) {
                    deleteRemoteBranchQuietly(repositoryName, branchName);
                    return new MergeResult(true, sha, "MERGED", msg);
                }
                return new MergeResult(false, null, "MERGE_REJECTED", msg);
            }

            // Fallback: merge branch directly into main via /merges
            String raw = restClient.post()
                    .uri("/repos/{owner}/{repo}/merges", githubOwner.trim(), repositoryName.trim())
                    .header("Authorization", "Bearer " + githubToken.trim())
                    .header("Accept", "application/vnd.github+json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "base", effectiveBase,
                            "head", branchName,
                            "commit_message", commitTitle == null ? ("Merge " + branchName) : commitTitle
                    ))
                    .retrieve()
                    .body(String.class);
            JsonNode json = objectMapper.readTree(raw);
            String sha = json.path("sha").asText(null);
            deleteRemoteBranchQuietly(repositoryName, branchName);
            return new MergeResult(true, sha, "MERGED", "Merged branch " + branchName + " into " + effectiveBase);
        } catch (RestClientResponseException ex) {
            log.warn("GitHub merge HTTP {} for repo={} branch={}: {}",
                    ex.getStatusCode().value(), repositoryName, branchName, ex.getResponseBodyAsString());
            return new MergeResult(false, null, "MERGE_FAILED",
                    "GitHub merge HTTP " + ex.getStatusCode().value() + ": " + ex.getStatusText());
        } catch (Exception ex) {
            log.warn("GitHub merge failed for repo={} branch={}: {}", repositoryName, branchName, ex.getMessage());
            return new MergeResult(false, null, "MERGE_FAILED", "GitHub merge error: " + ex.getMessage());
        }
    }

    /**
     * Polls GitHub Actions workflow runs for a pushed or merged commit SHA up to maxWaitMs.
     */
    public CiCheckResult awaitCommitWorkflowChecks(String repositoryName, String commitSha, long maxWaitMs) {
        if (!isGitHubConfigured() || commitSha == null || commitSha.isBlank()) {
            return new CiCheckResult("NO_WORKFLOW", "GitHub CI check skipped (missing token or commit SHA).", null);
        }
        long deadline = System.currentTimeMillis() + Math.max(5_000L, maxWaitMs);
        boolean sawAnyRun = false;
        String lastUrl = null;
        String lastSummary = "";

        while (System.currentTimeMillis() <= deadline) {
            try {
                String raw = restClient.get()
                        .uri("/repos/{owner}/{repo}/actions/runs?head_sha={sha}&per_page=10",
                                githubOwner.trim(), repositoryName.trim(), commitSha.trim())
                        .header("Authorization", "Bearer " + githubToken.trim())
                        .header("Accept", "application/vnd.github+json")
                        .retrieve()
                        .body(String.class);
                JsonNode runs = objectMapper.readTree(raw).path("workflow_runs");
                if (!runs.isArray() || runs.isEmpty()) {
                    if (!sawAnyRun && System.currentTimeMillis() + 6_000L <= deadline) {
                        sleepQuietly(5_000L);
                        sawAnyRun = true; // wait once for GitHub to register triggered run
                        continue;
                    }
                    return new CiCheckResult("NO_WORKFLOW",
                            "No GitHub Actions workflow triggered for commit " + shortSha(commitSha) + ".", null);
                }
                sawAnyRun = true;
                boolean allCompleted = true;
                boolean anyFailed = false;
                StringBuilder summary = new StringBuilder();
                for (JsonNode r : runs) {
                    String name = r.path("name").asText("workflow");
                    String status = r.path("status").asText("");
                    String conclusion = r.path("conclusion").asText("");
                    lastUrl = r.path("html_url").asText(lastUrl);
                    if (!"completed".equalsIgnoreCase(status)) {
                        allCompleted = false;
                    } else if (!"success".equalsIgnoreCase(conclusion) && !"skipped".equalsIgnoreCase(conclusion)
                            && !"neutral".equalsIgnoreCase(conclusion)) {
                        anyFailed = true;
                    }
                    if (!summary.isEmpty()) summary.append("; ");
                    summary.append(name).append("=").append("completed".equalsIgnoreCase(status) ? conclusion : status);
                }
                lastSummary = summary.toString();
                if (allCompleted) {
                    return new CiCheckResult(anyFailed ? "FAIL" : "PASS", lastSummary, lastUrl);
                }
            } catch (Exception ex) {
                log.debug("GitHub Actions poll failed for repo={} sha={}: {}", repositoryName, commitSha, ex.getMessage());
                return new CiCheckResult("NO_WORKFLOW", "Unable to query GitHub Actions: " + ex.getMessage(), null);
            }
            if (System.currentTimeMillis() + 6_000L > deadline) {
                break;
            }
            sleepQuietly(6_000L);
        }
        return new CiCheckResult("PENDING",
                "GitHub Actions still running (" + lastSummary + ") within check window.", lastUrl);
    }

    private void deleteRemoteBranchQuietly(String repositoryName, String branchName) {
        if (branchName == null || branchName.isBlank()
                || "main".equalsIgnoreCase(branchName) || "master".equalsIgnoreCase(branchName)) {
            return;
        }
        try {
            restClient.delete()
                    .uri("/repos/{owner}/{repo}/git/refs/heads/{branch}",
                            githubOwner.trim(), repositoryName.trim(), branchName.trim())
                    .header("Authorization", "Bearer " + githubToken.trim())
                    .header("Accept", "application/vnd.github+json")
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ignored) {
            // Non-critical branch cleanup
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String shortSha(String sha) {
        return sha != null && sha.length() > 8 ? sha.substring(0, 8) : sha;
    }
}
