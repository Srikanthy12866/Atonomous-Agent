package com.srikanth.aiagent.service;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Creates an isolated Git worktree for applying validated AI patches, commits on an isolated branch,
 * optionally pushes that branch for PR review, and keeps the worktree alive until sandbox tests complete.
 */
@Service
public class GitWorkspaceService {

    public record WorktreeApplyResult(
            boolean applied,
            boolean pushed,
            String branchName,
            String baseCommitSha,
            String commitSha,
            Path repoRoot,
            Path worktreeDir,
            String detail
    ) {}

    public WorktreeApplyResult applyPatchInIsolatedWorktree(
            Path repoRoot,
            String branchName,
            String diffContent,
            String commitMessage,
            boolean pushBranch) {
        if (repoRoot == null || !Files.isDirectory(repoRoot.resolve(".git"))) {
            return new WorktreeApplyResult(false, false, branchName, null, null, repoRoot, null,
                    "Git repository root is not configured or missing .git; stored as local patch artifact only.");
        }
        if (branchName == null || branchName.isBlank()
                || "main".equalsIgnoreCase(branchName.trim())
                || "master".equalsIgnoreCase(branchName.trim())) {
            throw new SecurityException("Cannot create isolated worktree on protected branch: " + branchName);
        }

        Path worktreeDir = null;
        try {
            String baseSha = runGit(repoRoot, List.of("git", "rev-parse", "HEAD")).trim();
            worktreeDir = Files.createTempDirectory("ai-wt-");
            runGit(repoRoot, List.of("git", "worktree", "add", "-B", branchName.trim(), worktreeDir.toString(), "HEAD"));

            Path patchFile = worktreeDir.resolve(".ai-proposed.patch");
            Files.writeString(patchFile, diffContent);
            runGit(worktreeDir, List.of("git", "apply", "--check", patchFile.toString()));
            runGit(worktreeDir, List.of("git", "apply", patchFile.toString()));
            Files.deleteIfExists(patchFile);

            runGit(worktreeDir, List.of("git", "add", "-A"));
            runGit(worktreeDir, List.of(
                    "git", "-c", "user.name=AI Ticket Agent", "-c", "user.email=ai-agent@local",
                    "commit", "-m", (commitMessage == null || commitMessage.isBlank()) ? "fix: AI proposed patch" : commitMessage
            ));

            String commitSha = runGit(worktreeDir, List.of("git", "rev-parse", "HEAD")).trim();
            boolean pushed = false;
            if (pushBranch) {
                runGit(worktreeDir, List.of("git", "push", "-u", "origin", branchName.trim()));
                pushed = true;
            }
            return new WorktreeApplyResult(true, pushed, branchName.trim(), baseSha, commitSha, repoRoot, worktreeDir,
                    "Patch applied and committed on isolated branch " + branchName.trim());
        } catch (Exception ex) {
            cleanupWorktree(repoRoot, worktreeDir);
            return new WorktreeApplyResult(false, false, branchName, null, null, repoRoot, null,
                    "Patch application failed: " + ex.getMessage());
        }
    }

    public boolean cleanupWorktree(Path repoRoot, Path worktreeDir) {
        if (worktreeDir == null) {
            return true;
        }
        try {
            if (repoRoot != null && Files.isDirectory(repoRoot.resolve(".git"))) {
                runGit(repoRoot, List.of("git", "worktree", "remove", "--force", worktreeDir.toString()));
            }
        } catch (Exception ignored) {
        }
        cleanupDir(worktreeDir);
        return !Files.exists(worktreeDir);
    }

    private String runGit(Path workingDir, List<String> command) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        boolean done = p.waitFor(20, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            throw new IllegalStateException("Git command timed out: " + String.join(" ", command));
        }
        String output = new String(p.getInputStream().readAllBytes());
        if (p.exitValue() != 0) {
            throw new IllegalStateException("Git command failed (" + p.exitValue() + "): " + output);
        }
        return output;
    }

    private void cleanupDir(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
