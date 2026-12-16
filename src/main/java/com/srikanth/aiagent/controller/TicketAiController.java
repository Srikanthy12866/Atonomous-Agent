package com.srikanth.aiagent.controller;

import com.srikanth.aiagent.dto.AiAgentDtos.*;
import com.srikanth.aiagent.entity.*;
import com.srikanth.aiagent.service.GeminiAiProvider;
import com.srikanth.aiagent.service.PullRequestAdapter;
import com.srikanth.aiagent.service.TicketAiOrchestratorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
public class TicketAiController {

    private final TicketAiOrchestratorService orchestrator;
    private final GeminiAiProvider geminiProvider;
    private final PullRequestAdapter pullRequestAdapter;
    private final boolean aiEnabled;
    private final String aiProvider;
    private final boolean sandboxEnabled;
    private final String workspaceBase;

    public TicketAiController(
            TicketAiOrchestratorService orchestrator,
            GeminiAiProvider geminiProvider,
            PullRequestAdapter pullRequestAdapter,
            @Value("${app.ai.enabled:true}") boolean aiEnabled,
            @Value("${app.ai.provider:heuristic}") String aiProvider,
            @Value("${app.ai.sandbox.enabled:false}") boolean sandboxEnabled,
            @Value("${app.git.workspace-base:}") String workspaceBase) {
        this.orchestrator = orchestrator;
        this.geminiProvider = geminiProvider;
        this.pullRequestAdapter = pullRequestAdapter;
        this.aiEnabled = aiEnabled;
        this.aiProvider = aiProvider;
        this.sandboxEnabled = sandboxEnabled;
        this.workspaceBase = workspaceBase;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        boolean ghReady = pullRequestAdapter.isGitHubConfigured();
        String testMode = sandboxEnabled
                ? "LOCAL_AND_GITHUB_CI"
                : (ghReady ? "GITHUB_ACTIONS_CI" : "DISABLED");
        return Map.of(
                "status", "UP",
                "service", "ai-ticket-agent",
                "aiEnabled", aiEnabled,
                "aiProvider", aiProvider,
                "llmConfigured", geminiProvider.isConfigured(),
                "sandboxEnabled", sandboxEnabled,
                "githubConfigured", ghReady,
                "testMode", testMode,
                "workspaceConfigured", (workspaceBase != null && !workspaceBase.isBlank()) || ghReady,
                "timestamp", Instant.now().toString()
        );
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs")
    public ResponseEntity<TicketAiRun> startRun(
            @PathVariable Long ticketId,
            @RequestBody StartAiRunRequest request,
            @RequestParam(defaultValue = "true") boolean async,
            @RequestHeader(value = "Authorization", required = false) String bearerToken,
            Authentication authentication) {
        if (async) {
            TicketAiRun pending = orchestrator.createPendingRun(ticketId, request, actor(authentication));
            if ("PENDING".equals(pending.getStatus())) {
                orchestrator.executeRunAsync(pending.getId(), request, bearerToken);
            }
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(pending);
        }
        TicketAiRun completed = orchestrator.startRun(ticketId, request, actor(authentication), bearerToken);
        return ResponseEntity.status(HttpStatus.CREATED).body(completed);
    }

    @GetMapping("/api/ai/runs")
    public List<TicketAiRun> listAllRuns(@RequestParam(required = false) String status) {
        return orchestrator.listAllRuns(status);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs")
    public List<TicketAiRun> listRuns(@PathVariable Long ticketId) {
        return orchestrator.listRuns(ticketId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}")
    public TicketAiRun getRun(@PathVariable Long ticketId, @PathVariable Long runId) {
        return orchestrator.getRun(ticketId, runId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/events")
    public List<TicketAiEvent> getEvents(@PathVariable Long ticketId, @PathVariable Long runId) {
        return orchestrator.getEvents(ticketId, runId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/artifacts")
    public List<TicketAiArtifact> getArtifacts(@PathVariable Long ticketId, @PathVariable Long runId) {
        return orchestrator.getArtifacts(ticketId, runId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/tests")
    public List<TicketTestRun> getTestRuns(@PathVariable Long ticketId, @PathVariable Long runId) {
        return orchestrator.getTestRuns(ticketId, runId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/tests/{testRunId}/logs")
    public Map<String, Object> getTestRunLogs(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @PathVariable Long testRunId) {
        TicketTestRun tr = orchestrator.getTestRunLogs(ticketId, runId, testRunId);
        return Map.of(
                "testRunId", tr.getId(),
                "commandKey", tr.getCommandKey(),
                "status", tr.getStatus(),
                "exitCode", tr.getExitCode() == null ? -1 : tr.getExitCode(),
                "cleanupSuccess", tr.isCleanupSuccess(),
                "stdoutLog", tr.getStdoutLog() == null ? "" : tr.getStdoutLog(),
                "stderrLog", tr.getStderrLog() == null ? "" : tr.getStderrLog(),
                "logsReference", tr.getLogsReference() == null ? "" : tr.getLogsReference()
        );
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/diff")
    public Map<String, Object> getDiff(@PathVariable Long ticketId, @PathVariable Long runId) {
        TicketAiPatch patch = orchestrator.getPatch(ticketId, runId);
        return Map.of(
                "aiRunId", runId,
                "repositoryName", patch.getRepositoryName() == null ? "" : patch.getRepositoryName(),
                "branchName", patch.getBranchName(),
                "commitSha", patch.getCommitSha() == null ? "" : patch.getCommitSha(),
                "patchChecksum", patch.getPatchChecksum(),
                "scopeValidated", patch.isScopeValidated(),
                "pullRequestUrl", patch.getPullRequestUrl() == null ? "" : patch.getPullRequestUrl(),
                "pullRequestStatus", patch.getPullRequestStatus() == null ? "PROPOSED_LOCAL" : patch.getPullRequestStatus(),
                "diffContent", patch.getDiffContent(),
                "explanation", patch.getExplanation() == null ? "" : patch.getExplanation()
        );
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/patches")
    public List<TicketAiPatch> getPatches(@PathVariable Long ticketId, @PathVariable Long runId) {
        return orchestrator.getPatches(ticketId, runId);
    }

    @GetMapping("/api/tickets/{ticketId}/ai/runs/{runId}/pull-request")
    public Map<String, Object> getPullRequest(@PathVariable Long ticketId, @PathVariable Long runId) {
        TicketAiPatch patch = orchestrator.getPatch(ticketId, runId);
        return Map.of(
                "aiRunId", runId,
                "branchName", patch.getBranchName(),
                "pullRequestUrl", patch.getPullRequestUrl() == null ? "" : patch.getPullRequestUrl(),
                "pullRequestStatus", patch.getPullRequestStatus() == null ? "PROPOSED_LOCAL" : patch.getPullRequestStatus()
        );
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/approve")
    public TicketAiRun approveRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestBody(required = false) ApprovalRequest request,
            Authentication authentication) {
        return orchestrator.approveRun(ticketId, runId, request, actor(authentication));
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/approve-and-deploy")
    public ResponseEntity<TicketAiRun> approveMergeAndDeploy(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestParam(defaultValue = "true") boolean async,
            @RequestBody(required = false) ApprovalRequest request,
            @RequestHeader(value = "Authorization", required = false) String bearerToken,
            Authentication authentication) {
        String reviewer = actor(authentication);
        TicketAiRun started = orchestrator.initiateApproveMergeAndDeploy(ticketId, runId, request, reviewer);
        if (async) {
            orchestrator.executeMergeAndDeployAsync(started.getId(), reviewer, bearerToken);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(started);
        }
        TicketAiRun completed = orchestrator.executeMergeAndDeploy(started, reviewer, bearerToken);
        return ResponseEntity.ok(completed);
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/reject")
    public TicketAiRun rejectRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestBody(required = false) ApprovalRequest request,
            Authentication authentication) {
        return orchestrator.rejectRun(ticketId, runId, request, actor(authentication));
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/verify")
    public TicketAiRun verifyRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            Authentication authentication) {
        return orchestrator.verifyRun(ticketId, runId, actor(authentication));
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/resolve")
    public TicketAiRun resolveRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestBody(required = false) ResolveRequest request,
            @RequestHeader(value = "Authorization", required = false) String bearerToken,
            Authentication authentication) {
        return orchestrator.resolveRun(ticketId, runId, request, actor(authentication), bearerToken);
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/reopen")
    public TicketAiRun reopenRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestBody(required = false) ReopenRequest request,
            @RequestHeader(value = "Authorization", required = false) String bearerToken,
            Authentication authentication) {
        return orchestrator.reopenRun(ticketId, runId, request, actor(authentication), bearerToken);
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/retry")
    @ResponseStatus(HttpStatus.CREATED)
    public TicketAiRun retryRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            @RequestParam(defaultValue = "false") boolean async,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "Authorization", required = false) String bearerToken,
            Authentication authentication) {
        String additionalInfo = body != null && body.get("additionalInfo") != null
                ? String.valueOf(body.get("additionalInfo"))
                : null;
        StartAiRunRequest req = null;
        if (body != null && body.get("title") != null) {
            req = new StartAiRunRequest(
                    body.get("ticketCode") != null ? String.valueOf(body.get("ticketCode")) : null,
                    body.get("appSource") != null ? String.valueOf(body.get("appSource")) : null,
                    String.valueOf(body.get("title")),
                    body.get("description") != null ? String.valueOf(body.get("description")) : null,
                    body.get("priority") != null ? String.valueOf(body.get("priority")) : null,
                    body.get("systemInfo") != null ? String.valueOf(body.get("systemInfo")) : null,
                    body.get("idempotencyKey") != null ? String.valueOf(body.get("idempotencyKey")) : null,
                    actor(authentication),
                    null,
                    null,
                    null
            );
        }
        return orchestrator.retryRun(ticketId, runId, req, actor(authentication), bearerToken, additionalInfo, async);
    }

    @PostMapping("/api/tickets/{ticketId}/ai/runs/{runId}/cancel")
    public TicketAiRun cancelRun(
            @PathVariable Long ticketId,
            @PathVariable Long runId,
            Authentication authentication) {
        return orchestrator.cancelRun(ticketId, runId, actor(authentication));
    }

    @PostMapping("/api/tickets/{ticketId}/ai/feedback")
    @ResponseStatus(HttpStatus.CREATED)
    public TicketApproval addFeedback(
            @PathVariable Long ticketId,
            @RequestBody FeedbackRequest request,
            Authentication authentication) {
        return orchestrator.addFeedback(ticketId, request, actor(authentication));
    }

    private String actor(Authentication auth) {
        return auth != null && auth.getName() != null ? auth.getName() : "admin";
    }
}
