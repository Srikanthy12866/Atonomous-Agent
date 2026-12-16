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
            "Go-Seek", "srikanthy", "go-seek-backend", "auth-service", "email-service", "ai-ticket-agent", "Atonomous-Agent"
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
        if (repositoryName == null) {
            return null;
        }
        String trimmed = repositoryName.trim();
        if (!ALLOWED_REPOS.contains(trimmed)) {
            return null;
        }
        Path base = null;
        if (workspaceBase != null && !workspaceBase.isBlank()) {
            base = Path.of(workspaceBase.trim()).normalize();
        } else {
            Path cwdParent = Path.of("").toAbsolutePath().normalize().getParent();
            if (cwdParent != null && Files.isDirectory(cwdParent.resolve(trimmed))) {
                base = cwdParent;
            }
        }
        if (base == null) {
            return null;
        }
        Path candidate = base.resolve(trimmed).normalize();
        if (!candidate.startsWith(base) || !Files.isDirectory(candidate)) {
            return null;
        }
        return candidate;
    }

    public String inferRepositoryFromSource(String appSource) {
        if (appSource == null || appSource.isBlank()) {
            return "go-seek-backend";
        }
        String trimmed = appSource.trim();
        for (String allowed : ALLOWED_REPOS) {
            if (allowed.equalsIgnoreCase(trimmed)) {
                return "ai-ticket-agent".equalsIgnoreCase(allowed) ? "Atonomous-Agent" : allowed;
            }
        }
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("backend") || lower.contains("taskmanager")) {
            return "go-seek-backend";
        }
        if (lower.contains("srikanthy") || lower.contains("portfolio") || lower.contains("frontend") || lower.contains("website") || lower.contains("ui")) {
            return "srikanthy";
        }
        if (lower.contains("auth")) {
            return "auth-service";
        }
        if (lower.contains("email")) {
            return "email-service";
        }
        if (lower.contains("ai") || lower.contains("agent") || lower.contains("autonomous") || lower.contains("atonomous")) {
            return "Atonomous-Agent";
        }
        if (lower.contains("go-seek") || lower.contains("goseek") || lower.contains("desktop") || lower.contains("electron")) {
            return "Go-Seek";
        }
        return "go-seek-backend";
    }

    public Map<String, String> discoverRelevantSnippets(String repositoryName, String queryText) {
        Path root = resolveRepoRoot(repositoryName);
        if (root == null) {
            return Map.of();
        }
        Path srcDir = root.resolve("src");
        if (!Files.isDirectory(srcDir)) {
            return Map.of();
        }
        List<String> keywords = java.util.Arrays.stream((queryText == null ? "" : queryText).toLowerCase().split("[^a-z0-9]+"))
                .filter(w -> w.length() >= 4)
                .distinct()
                .limit(12)
                .toList();
        try (var stream = Files.walk(srcDir, 8)) {
            List<String> candidatePaths = stream
                    .filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .filter(p -> p.endsWith(".java") || p.endsWith(".jsx") || p.endsWith(".js") || p.endsWith(".ts") || p.endsWith(".tsx"))
                    .filter(p -> FORBIDDEN_FRAGMENTS.stream().noneMatch(f -> p.toLowerCase().contains(f)))
                    .sorted((a, b) -> Integer.compare(scorePath(b, keywords), scorePath(a, keywords)))
                    .limit(4)
                    .toList();
            return readSafeSnippets(repositoryName, candidatePaths);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private int scorePath(String path, List<String> keywords) {
        String lower = path.toLowerCase();
        int score = 0;
        for (String kw : keywords) {
            if (lower.contains(kw)) score += 2;
        }
        if (lower.contains("controller") || lower.contains("service") || lower.contains("pages")) score += 1;
        return score;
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
