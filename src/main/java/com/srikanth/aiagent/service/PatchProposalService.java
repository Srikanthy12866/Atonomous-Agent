package com.srikanth.aiagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.srikanth.aiagent.entity.TicketAiPatch;
import com.srikanth.aiagent.repository.TicketAiPatchRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Validates proposed code patches against strict repository scope rules:
 * rejects path traversal, production secrets/configs, and direct main-branch writes.
 */
@Service
public class PatchProposalService {

    private static final Set<String> ALLOWED_REPO_PREFIXES = Set.of(
            "Go-Seek/src/", "srikanthy/src/", "go-seek-backend/src/",
            "auth-service/src/", "email-service/src/", "ai-ticket-agent/src/", "Atonomous-Agent/src/", "docs/"
    );

    private static final List<String> FORBIDDEN_PATH_FRAGMENTS = List.of(
            "..", ".env", "secrets/", "application.properties", "application-prod",
            ".github/workflows/", "id_rsa", ".pem", ".key"
    );

    private final TicketAiPatchRepository patchRepository;
    private final ObjectMapper objectMapper;

    public PatchProposalService(TicketAiPatchRepository patchRepository, ObjectMapper objectMapper) {
        this.patchRepository = patchRepository;
        this.objectMapper = objectMapper;
    }

    public void validatePatchScope(List<String> changedFiles, String branchName) {
        validatePatchScope(changedFiles, branchName, null);
    }

    public void validatePatchScope(List<String> changedFiles, String branchName, String repositoryName) {
        if (branchName == null || branchName.isBlank()
                || "main".equalsIgnoreCase(branchName.trim())
                || "master".equalsIgnoreCase(branchName.trim())) {
            throw new SecurityException("AI patches must target an isolated branch, never main/master");
        }
        if (changedFiles == null || changedFiles.isEmpty()) {
            throw new IllegalArgumentException("changedFiles cannot be empty");
        }
        for (String rawPath : changedFiles) {
            if (rawPath == null || rawPath.isBlank()) {
                throw new SecurityException("Blank file path in patch");
            }
            String normalized = rawPath.trim().replace('\\', '/');
            if (normalized.startsWith("/")) {
                throw new SecurityException("Absolute paths are forbidden in AI patches: " + normalized);
            }
            for (String forbidden : FORBIDDEN_PATH_FRAGMENTS) {
                if (normalized.toLowerCase().contains(forbidden)) {
                    throw new SecurityException("Path touches restricted config or secret location: " + normalized);
                }
            }
            String scopedPath = normalized;
            if (repositoryName != null && !repositoryName.isBlank()
                    && (normalized.startsWith("src/") || normalized.startsWith("docs/"))) {
                scopedPath = repositoryName.trim() + "/" + normalized;
            }
            boolean inAllowedScope = ALLOWED_REPO_PREFIXES.stream().anyMatch(scopedPath::startsWith);
            if (!inAllowedScope) {
                throw new SecurityException("Path is outside approved repository scope: " + normalized);
            }
        }
    }

    public TicketAiPatch recordPatchProposal(
            Long aiRunId,
            String branchName,
            String baseCommitSha,
            String commitSha,
            String diffContent,
            List<String> changedFiles,
            String explanation,
            String pullRequestUrl) {
        return recordPatchProposal(aiRunId, null, branchName, baseCommitSha, commitSha, diffContent, changedFiles, explanation, pullRequestUrl);
    }

    public TicketAiPatch recordPatchProposal(
            Long aiRunId,
            String repositoryName,
            String branchName,
            String baseCommitSha,
            String commitSha,
            String diffContent,
            List<String> changedFiles,
            String explanation,
            String pullRequestUrl) {
        validatePatchScope(changedFiles, branchName, repositoryName);
        if (diffContent == null || diffContent.isBlank()) {
            throw new IllegalArgumentException("diffContent cannot be blank");
        }

        TicketAiPatch patch = new TicketAiPatch();
        patch.setAiRunId(aiRunId);
        patch.setBranchName(branchName.trim());
        patch.setBaseCommitSha(baseCommitSha);
        patch.setCommitSha(commitSha);
        patch.setDiffContent(diffContent);
        patch.setChangedFilesJson(writeJson(changedFiles));
        patch.setExplanation(explanation);
        patch.setPatchChecksum(sha256Hex(diffContent));
        patch.setPullRequestUrl(pullRequestUrl);
        patch.setPullRequestStatus(pullRequestUrl != null && !pullRequestUrl.isBlank() ? "OPEN" : "PROPOSED_LOCAL");
        patch.setScopeValidated(true);
        return patchRepository.save(patch);
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            return "";
        }
    }
}
