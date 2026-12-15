package com.srikanth.aiagent.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Isolated sandbox test runner with fixed server-side command mappings, per-command Docker images
 * (Maven/JDK for backend, Node.js for frontend), strict timeout enforcement, and workspace cleanup.
 * Targets the isolated patched Git worktree when provided.
 */
@Component
@Primary
public class ProcessSandboxTestRunner implements SandboxTestRunner {

    public static final Map<String, List<String>> ALLOWLISTED_COMMANDS = Map.of(
            "backend.unit", List.of("mvn", "test", "-B"),
            "backend.security", List.of("mvn", "test", "-Dtest=*Security*,*RateLimiting*,*BotProtection*", "-B"),
            "frontend.unit", List.of("npm", "test", "--", "--watchAll=false"),
            "frontend.build", List.of("npm", "run", "build"),
            "diagnostics.readonly", List.of("java", "-version")
    );

    private static final Map<String, String> DOCKER_IMAGES = Map.of(
            "backend.unit", "maven:3.9.9-eclipse-temurin-17",
            "backend.security", "maven:3.9.9-eclipse-temurin-17",
            "frontend.unit", "node:20-alpine",
            "frontend.build", "node:20-alpine",
            "diagnostics.readonly", "eclipse-temurin:17-jdk-alpine"
    );

    private final boolean sandboxEnabled;
    private final String sandboxMode;
    private final long timeoutMs;
    private final String workspaceRoot;

    public ProcessSandboxTestRunner(
            @Value("${app.ai.sandbox.enabled:false}") boolean sandboxEnabled,
            @Value("${app.ai.sandbox.mode:local}") String sandboxMode,
            @Value("${app.ai.sandbox.timeout-ms:30000}") long timeoutMs,
            @Value("${app.ai.sandbox.workspace-root:}") String workspaceRoot) {
        this.sandboxEnabled = sandboxEnabled;
        this.sandboxMode = sandboxMode;
        this.timeoutMs = timeoutMs;
        this.workspaceRoot = workspaceRoot;
    }

    @Override
    public SandboxTestResult runAllowlistedTest(String commandKey, Path targetWorkspace) {
        List<String> cmd = ALLOWLISTED_COMMANDS.get(commandKey);
        if (cmd == null) {
            throw new SecurityException("Command key is not allowlisted: " + commandKey);
        }

        Instant started = Instant.now();
        if (!sandboxEnabled) {
            return new SandboxTestResult(
                    "SANDBOX_VERIFICATION",
                    commandKey,
                    "SKIPPED",
                    null,
                    true,
                    null,
                    0L,
                    "Sandbox execution is disabled (app.ai.sandbox.enabled=false). Timeout budget: " + timeoutMs + "ms.",
                    "",
                    "",
                    "sandbox://skipped/" + commandKey,
                    started,
                    started
            );
        }

        Path ownedTempDir = null;
        Process process = null;
        try {
            Path effectiveWorkspace;
            if (targetWorkspace != null && Files.isDirectory(targetWorkspace)) {
                effectiveWorkspace = targetWorkspace;
            } else if (workspaceRoot != null && !workspaceRoot.isBlank() && Files.isDirectory(Path.of(workspaceRoot.trim()))) {
                effectiveWorkspace = Path.of(workspaceRoot.trim());
            } else if (!"diagnostics.readonly".equals(commandKey)) {
                return new SandboxTestResult(
                        "SANDBOX_VERIFICATION",
                        commandKey,
                        "SKIPPED",
                        null,
                        true,
                        null,
                        0L,
                        "No repository workspace or patched Git worktree available for " + commandKey + ".",
                        "",
                        "",
                        "sandbox://no-workspace/" + commandKey,
                        started,
                        started
                );
            } else {
                ownedTempDir = Files.createTempDirectory("ai-sandbox-");
                effectiveWorkspace = ownedTempDir;
            }

            List<String> effectiveCmd = "docker".equalsIgnoreCase(sandboxMode)
                    ? buildDockerIsolatedCommand(commandKey, effectiveWorkspace, cmd)
                    : cmd;

            ProcessBuilder pb = new ProcessBuilder(effectiveCmd);
            pb.directory(effectiveWorkspace.toFile());
            // Strip sensitive environment variables from sandbox child process
            pb.environment().remove("AI_API_KEY");
            pb.environment().remove("JWT_SECRET");
            pb.environment().remove("INTERNAL_SERVICE_KEY");
            pb.environment().remove("AI_DB_PASSWORD");
            pb.environment().remove("GITHUB_TOKEN");

            process = pb.start();
            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            long duration = Math.max(0L, Instant.now().toEpochMilli() - started.toEpochMilli());

            if (!finished) {
                process.destroyForcibly();
                return new SandboxTestResult(
                        "SANDBOX_VERIFICATION",
                        commandKey,
                        "TIMEOUT",
                        null,
                        cleanupDirectory(ownedTempDir),
                        null,
                        duration,
                        "Sandbox execution exceeded timeoutMs=" + timeoutMs + " and was terminated.",
                        "",
                        "Timed out after " + timeoutMs + "ms",
                        "sandbox://timeout/" + commandKey,
                        started,
                        Instant.now()
                );
            }

            int exitCode = process.exitValue();
            String stdout = truncateLog(new String(process.getInputStream().readAllBytes()));
            String stderr = truncateLog(new String(process.getErrorStream().readAllBytes()));
            boolean cleanupOk = cleanupDirectory(ownedTempDir);
            ownedTempDir = null;

            return new SandboxTestResult(
                    "SANDBOX_VERIFICATION",
                    commandKey,
                    exitCode == 0 ? "PASS" : "FAIL",
                    exitCode,
                    cleanupOk,
                    null,
                    duration,
                    "ExitCode=" + exitCode + (cleanupOk ? "" : " (cleanup failed)"),
                    stdout,
                    stderr,
                    "sandbox://logs/" + commandKey + "/" + started.toEpochMilli(),
                    started,
                    Instant.now()
            );
        } catch (Exception ex) {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            boolean cleanupOk = cleanupDirectory(ownedTempDir);
            return new SandboxTestResult(
                    "SANDBOX_VERIFICATION",
                    commandKey,
                    "FAIL",
                    -1,
                    cleanupOk,
                    null,
                    Math.max(0L, Instant.now().toEpochMilli() - started.toEpochMilli()),
                    "Sandbox execution error: " + ex.getMessage(),
                    "",
                    ex.getMessage(),
                    "sandbox://error/" + commandKey,
                    started,
                    Instant.now()
            );
        } finally {
            if (ownedTempDir != null) {
                cleanupDirectory(ownedTempDir);
            }
        }
    }

    private List<String> buildDockerIsolatedCommand(String commandKey, Path workspace, List<String> innerCmd) {
        String image = DOCKER_IMAGES.getOrDefault(commandKey, "eclipse-temurin:17-jdk-alpine");
        var cmd = new java.util.ArrayList<String>();
        cmd.addAll(List.of(
                "docker", "run", "--rm",
                "--network=none",
                "--cpus=1",
                "--memory=512m",
                "-v", workspace.toAbsolutePath() + ":/workspace",
                "-w", "/workspace",
                image
        ));
        cmd.addAll(innerCmd);
        return cmd;
    }

    private boolean cleanupDirectory(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return true;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
            return !Files.exists(dir);
        } catch (IOException ex) {
            return false;
        }
    }

    private String truncateLog(String log) {
        if (log == null) return "";
        return log.length() > 4000 ? log.substring(0, 4000) + "\n...[truncated]" : log;
    }
}
