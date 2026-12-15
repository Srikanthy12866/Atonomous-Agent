package com.srikanth.aiagent.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ticket_test_runs", indexes = {
        @Index(name = "idx_ai_test_runs_run", columnList = "ai_run_id")
})
public class TicketTestRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ai_run_id", nullable = false)
    private Long aiRunId;

    @Column(name = "test_type", nullable = false, length = 60)
    private String testType;

    @Column(name = "command_key", nullable = false, length = 80)
    private String commandKey;

    @Column(nullable = false, length = 40)
    private String status; // PASS, FAIL, TIMEOUT, CANCELLED, SKIPPED

    @Column(name = "exit_code")
    private Integer exitCode;

    @Column(name = "cleanup_success", nullable = false)
    private boolean cleanupSuccess = true;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(columnDefinition = "TEXT")
    private String summary;

    @Column(name = "stdout_log", columnDefinition = "TEXT")
    private String stdoutLog;

    @Column(name = "stderr_log", columnDefinition = "TEXT")
    private String stderrLog;

    @Column(name = "logs_reference", length = 255)
    private String logsReference;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAiRunId() { return aiRunId; }
    public void setAiRunId(Long aiRunId) { this.aiRunId = aiRunId; }
    public String getTestType() { return testType; }
    public void setTestType(String testType) { this.testType = testType; }
    public String getCommandKey() { return commandKey; }
    public void setCommandKey(String commandKey) { this.commandKey = commandKey; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getExitCode() { return exitCode; }
    public void setExitCode(Integer exitCode) { this.exitCode = exitCode; }
    public boolean isCleanupSuccess() { return cleanupSuccess; }
    public void setCleanupSuccess(boolean cleanupSuccess) { this.cleanupSuccess = cleanupSuccess; }
    public String getCommitSha() { return commitSha; }
    public void setCommitSha(String commitSha) { this.commitSha = commitSha; }
    public Long getDurationMs() { return durationMs; }
    public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getStdoutLog() { return stdoutLog; }
    public void setStdoutLog(String stdoutLog) { this.stdoutLog = stdoutLog; }
    public String getStderrLog() { return stderrLog; }
    public void setStderrLog(String stderrLog) { this.stderrLog = stderrLog; }
    public String getLogsReference() { return logsReference; }
    public void setLogsReference(String logsReference) { this.logsReference = logsReference; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
}
