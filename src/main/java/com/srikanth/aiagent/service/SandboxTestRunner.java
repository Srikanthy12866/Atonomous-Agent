package com.srikanth.aiagent.service;

import java.nio.file.Path;
import java.time.Instant;

public interface SandboxTestRunner {
    record SandboxTestResult(
            String testType,
            String commandKey,
            String status, // PASS, FAIL, TIMEOUT, CANCELLED, SKIPPED
            Integer exitCode,
            boolean cleanupSuccess,
            String commitSha,
            long durationMs,
            String summary,
            String stdoutLog,
            String stderrLog,
            String logsReference,
            Instant startedAt,
            Instant completedAt
    ) {}

    default SandboxTestResult runAllowlistedTest(String commandKey) {
        return runAllowlistedTest(commandKey, null);
    }

    SandboxTestResult runAllowlistedTest(String commandKey, Path targetWorkspace);
}
