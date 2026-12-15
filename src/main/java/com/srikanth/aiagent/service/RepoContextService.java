package com.srikanth.aiagent.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Safely reads bounded, non-secret source files from approved repository directories
 * so the AI provider can inspect relevant code when generating patches.
 */
@Service
public class RepoContextService {

    private static final Set<String> ALLOWED_REPOS = Set.of(
            "Go-Seek", "srikanthy", "go-seek-backend", "auth-service", "email-service", "ai-ticket-agent"
    );

    private static final List<String> FORBIDDEN_FRAGMENTS = List.of(
            ".env", "application.properties", "secrets", ".pem", ".key", "id_rsa"
    );

    private final String workspaceBase;
    private final AiSanitizer sanitizer;

    public RepoContextService(
            @Value("${app.git.workspace-base:}") String workspaceBase,
            AiSanitizer sanitizer) {
        this.workspaceBase = workspaceBase;
        this.sanitizer = sanitizer;
    }

    public Path resolveRepoRoot(String repositoryName) {
        if (workspaceBase == null || workspaceBase.isBlank() || repositoryName == null) {
            return null;
        }
        String trimmed = repositoryName.trim();
        if (!ALLOWED_REPOS.contains(trimmed)) {
            return null;
        }
        Path base = Path.of(workspaceBase.trim()).normalize();
        Path candidate = base.resolve(trimmed).normalize();
        if (!candidate.startsWith(base) || !Files.isDirectory(candidate)) {
            return null;
        }
        return candidate;
    }

    public Map<String, String> readSafeSnippets(String repositoryName, List<String> relativePaths) {
        Path root = resolveRepoRoot(repositoryName);
        if (root == null || relativePaths == null || relativePaths.isEmpty()) {
            return Map.of();
        }
        Map<String, String> snippets = new LinkedHashMap<>();
        for (String raw : relativePaths.stream().limit(5).toList()) {
            if (raw == null || raw.isBlank()) continue;
            String normalized = raw.trim().replace('\\', '/');
            if (normalized.contains("..") || normalized.startsWith("/")) continue;
            if (FORBIDDEN_FRAGMENTS.stream().anyMatch(f -> normalized.toLowerCase().contains(f))) continue;

            Path file = root.resolve(normalized).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file)) continue;
            try {
                String content = Files.readString(file);
                if (content.length() > 3000) {
                    content = content.substring(0, 3000) + "\n...[truncated]";
                }
                snippets.put(normalized, sanitizer.sanitize(content));
            } catch (Exception ignored) {
            }
        }
        return snippets;
    }
}
