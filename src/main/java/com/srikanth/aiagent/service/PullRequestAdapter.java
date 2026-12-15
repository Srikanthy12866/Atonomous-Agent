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

import java.util.Map;

/**
 * Pull-request adapter. Opens a GitHub PR via REST API when GITHUB_TOKEN is configured and the branch
 * was pushed; otherwise reports that PR creation is unavailable and relies on a local patch artifact.
 * Never auto-merges pull requests.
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
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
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
        if (!isGitHubConfigured() || !branchPushed || repositoryName == null || repositoryName.isBlank()) {
            return new PullRequestResult(
                    false,
                    null,
                    "LOCAL_PATCH_ONLY",
                    "GitHub PR creation is not configured or branch was not pushed; safe local patch artifact recorded."
            );
        }

        try {
            String response = restClient.post()
                    .uri("/repos/{owner}/{repo}/pulls", githubOwner.trim(), repositoryName.trim())
                    .header("Authorization", "Bearer " + githubToken.trim())
                    .header("Accept", "application/vnd.github+json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "title", title,
                            "head", branchName,
                            "base", "main",
                            "body", body == null ? "Automated AI-proposed fix awaiting review." : body
                    ))
                    .retrieve()
                    .body(String.class);

            JsonNode json = objectMapper.readTree(response);
            String htmlUrl = json.path("html_url").asText(null);
            if (htmlUrl != null && !htmlUrl.isBlank()) {
                return new PullRequestResult(true, htmlUrl, "OPEN", "Pull request created on GitHub.");
            }
            return new PullRequestResult(false, null, "PR_CREATION_FAILED", "GitHub response did not include html_url.");
        } catch (Exception ex) {
            log.warn("GitHub PR creation failed for repo={} branch={}: {}", repositoryName, branchName, ex.getMessage());
            return new PullRequestResult(false, null, "PR_CREATION_FAILED", "GitHub PR error: " + ex.getMessage());
        }
    }
}
