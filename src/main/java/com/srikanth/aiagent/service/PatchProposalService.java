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

    private static final List<String> EDITABLE_ROOTS = List.of("src/", "tests/", "test/", "docs/");

    /** Read-only guard: never feed secrets / credentials / traversal paths to the model. */
    public void validateReadPath(String path) {
        if (path == null || path.isBlank()) {
            throw new SecurityException("Missing file path");
        }
        String normalized = path.trim().replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains("..")) {
            throw new SecurityException("Illegal path: " + normalized);
        }
        String lower = normalized.toLowerCase();
        for (String forbidden : List.of(".env", "secrets/", "id_rsa", ".pem", ".key", "application.properties", "application-prod")) {
            if (lower.contains(forbidden)) {
                throw new SecurityException("Path is not readable by the agent: " + normalized);
            }
        }
    }

    /**
     * Validates a repository-relative path proposed by the model for editing. Only source, test and
     * documentation trees are editable; build files, workflows, secrets and configuration are not.
     */
    public void validateEditPath(String repository, String path) {
        if (repository == null || repository.isBlank()) {
            throw new SecurityException("Edit is missing a repository name");
        }
        if (path == null || path.isBlank()) {
            throw new SecurityException("Edit is missing a file path");
        }
        String normalized = path.trim().replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains("..") || normalized.contains("//")) {
            throw new SecurityException("Illegal path in edit: " + normalized);
        }
        String lower = normalized.toLowerCase();
        for (String forbidden : FORBIDDEN_PATH_FRAGMENTS) {
            if (lower.contains(forbidden)) {
                throw new SecurityException("Path touches restricted config or secret location: " + normalized);
            }
        }
        if (EDITABLE_ROOTS.stream().noneMatch(normalized::startsWith)) {
            throw new SecurityException("Only files under src/, tests/ or docs/ may be edited: " + normalized);
        }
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
        String[] allowedScopedRoots = {"src/", "tests/", "test/", "docs/"};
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
            if (repositoryName != null && !repositoryName.isBlank()) {
                for (String rootPrefix : allowedScopedRoots) {
                    if (normalized.startsWith(rootPrefix)) {
                        scopedPath = repositoryName.trim() + "/src/" + normalized.substring(rootPrefix.length());
                        break;
                    }
                }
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
        patch.setRepositoryName(repositoryName);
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

    public TicketAiPatch recordRepositoryPatch(
            Long aiRunId,
            String repositoryName,
            String branchName,
            String baseCommitSha,
            String commitSha,
            String diffContent,
            List<String> changedFiles,
            String explanation,
            Integer pullRequestNumber,
            String pullRequestUrl,
            String pullRequestStatus) {
        validatePatchScope(changedFiles, branchName, repositoryName);
        String effectiveDiff = (diffContent == null || diffContent.isBlank()) ? "(empty diff)" : diffContent;
        TicketAiPatch patch = new TicketAiPatch();
        patch.setAiRunId(aiRunId);
        patch.setRepositoryName(repositoryName);
        patch.setBranchName(branchName.trim());
        patch.setBaseCommitSha(baseCommitSha);
        patch.setCommitSha(commitSha);
        patch.setDiffContent(effectiveDiff);
        patch.setChangedFilesJson(writeJson(changedFiles));
        patch.setExplanation(explanation);
        patch.setPatchChecksum(sha256Hex(effectiveDiff));
        patch.setPullRequestNumber(pullRequestNumber);
        patch.setPullRequestUrl(pullRequestUrl);
        patch.setPullRequestStatus(pullRequestStatus != null ? pullRequestStatus
                : (pullRequestUrl != null && !pullRequestUrl.isBlank() ? "OPEN" : "BRANCH_PUSHED"));
        patch.setMergeStatus("AWAITING_ADMIN_APPROVAL");
        patch.setDeployStatus("PENDING_APPROVAL");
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
