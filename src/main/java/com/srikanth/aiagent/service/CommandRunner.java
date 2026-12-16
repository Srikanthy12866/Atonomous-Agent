package com.srikanth.aiagent.service;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs an external process with a hard timeout, without ever deadlocking on a full stdout/stderr pipe
 * (output goes to temp files) and with a minimal allow-listed environment so that service secrets
 * (AI_API_KEY, JWT_SECRET, GITHUB_TOKEN, DB credentials, ...) are never inherited by child processes.
 */
@Component
public class CommandRunner {

    public record Result(int exitCode, boolean timedOut, String stdout, String stderr, long durationMs) {
        public boolean ok() {
            return !timedOut && exitCode == 0;
        }
    }

    private static final Set<String> ENV_ALLOWLIST = Set.of(
            "PATH", "HOME", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR", "TMP", "TEMP",
            "MAVEN_OPTS", "MAVEN_CONFIG", "M2_HOME", "NODE_OPTIONS", "USER", "LOGNAME", "SHELL", "TERM");

    private static final int MAX_LOG_CHARS = 12_000;

    public Result run(Path dir, List<String> command, long timeoutMs, Map<String, String> extraEnv) {
        long started = System.currentTimeMillis();
        Path out = null;
        Path err = null;
        Process process = null;
        try {
            out = Files.createTempFile("ai-cmd-out-", ".log");
            err = Files.createTempFile("ai-cmd-err-", ".log");
            ProcessBuilder pb = new ProcessBuilder(command);
            if (dir != null) {
                pb.directory(dir.toFile());
            }
            pb.environment().keySet().retainAll(ENV_ALLOWLIST);
            pb.environment().put("CI", "true");
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            if (extraEnv != null) {
                pb.environment().putAll(extraEnv);
            }
            pb.redirectOutput(out.toFile());
            pb.redirectError(err.toFile());
            process = pb.start();
            process.getOutputStream().close();

            boolean finished = process.waitFor(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!finished) {
                killTree(process);
            }
            long duration = System.currentTimeMillis() - started;
            return new Result(finished ? process.exitValue() : -1, !finished, tail(out), tail(err), duration);
        } catch (IOException ex) {
            return new Result(-1, false, "", String.valueOf(ex.getMessage()), System.currentTimeMillis() - started);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (process != null) {
                killTree(process);
            }
            return new Result(-1, false, "", "Interrupted", System.currentTimeMillis() - started);
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static void killTree(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static String tail(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.length() <= MAX_LOG_CHARS) {
                return text;
            }
            return "...[" + (text.length() - MAX_LOG_CHARS) + " earlier characters truncated]...\n"
                    + text.substring(text.length() - MAX_LOG_CHARS);
        } catch (IOException ex) {
            return "";
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // best effort
        }
    }
}
