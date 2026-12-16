package com.srikanth.aiagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.srikanth.aiagent.client.BackendTicketClient;
import com.srikanth.aiagent.client.EmailNotificationClient;
import com.srikanth.aiagent.dto.AiAgentDtos.*;
import com.srikanth.aiagent.dto.AiStructuredOutput;
import com.srikanth.aiagent.dto.AnalyzeTicketRequest;
import com.srikanth.aiagent.entity.*;
import com.srikanth.aiagent.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Service
public class TicketAiOrchestratorService {

    private static final Logger log = LoggerFactory.getLogger(TicketAiOrchestratorService.class);
    private static final Set<String> ACTIVE_STATUSES = Set.of("PENDING", "ANALYZING", "CODE_GENERATED", "TESTING");

    private final TicketAiRunRepository runRepository;
    private final TicketAiEventRepository eventRepository;
    private final TicketTestRunRepository testRunRepository;
    private final TicketAiArtifactRepository artifactRepository;
    private final TicketApprovalRepository approvalRepository;
    private final TicketAiPatchRepository patchRepository;
    private final AiSanitizer sanitizer;
    private final AiResponseValidator validator;
    private final AiToolRegistry toolRegistry;
    private final HeuristicAiProvider heuristicProvider;
    private final GeminiAiProvider geminiProvider;
    private final SandboxTestRunner sandboxTestRunner;
    private final PatchProposalService patchProposalService;
    private final RepoContextService repoContextService;
    private final GitWorkspaceService gitWorkspaceService;
    private final PullRequestAdapter pullRequestAdapter;
    private final BackendTicketClient backendTicketClient;
    private final EmailNotificationClient emailNotificationClient;
    private final AiKafkaEventPublisher kafkaPublisher;
    private final ObjectMapper objectMapper;
    private final boolean aiEnabled;
    private final boolean requireCanonicalTicket;
    private final boolean autoResolveLowRisk;
    private final double lowRiskConfidenceThreshold;
    private final String configuredProvider;
    private final String promptVersion;
    private final String adminEmail;

    public TicketAiOrchestratorService(
            TicketAiRunRepository runRepository,
            TicketAiEventRepository eventRepository,
            TicketTestRunRepository testRunRepository,
            TicketAiArtifactRepository artifactRepository,
            TicketApprovalRepository approvalRepository,
            TicketAiPatchRepository patchRepository,
            AiSanitizer sanitizer,
            AiResponseValidator validator,
            AiToolRegistry toolRegistry,
            HeuristicAiProvider heuristicProvider,
            GeminiAiProvider geminiProvider,
            SandboxTestRunner sandboxTestRunner,
            PatchProposalService patchProposalService,
            RepoContextService repoContextService,
            GitWorkspaceService gitWorkspaceService,
            PullRequestAdapter pullRequestAdapter,
            BackendTicketClient backendTicketClient,
            EmailNotificationClient emailNotificationClient,
            AiKafkaEventPublisher kafkaPublisher,
            ObjectMapper objectMapper,
            @Value("${app.ai.enabled:true}") boolean aiEnabled,
            @Value("${app.ai.require-canonical-ticket:false}") boolean requireCanonicalTicket,
            @Value("${app.ai.auto-resolve-low-risk:false}") boolean autoResolveLowRisk,
            @Value("${app.ai.low-risk-confidence-threshold:0.90}") double lowRiskConfidenceThreshold,
            @Value("${app.ai.provider:heuristic}") String configuredProvider,
            @Value("${app.ai.prompt-version:v1}") String promptVersion,
            @Value("${app.notification.admin-email:srikanthy12866@gmail.com}") String adminEmail) {
        this.runRepository = runRepository;
        this.eventRepository = eventRepository;
        this.testRunRepository = testRunRepository;
        this.artifactRepository = artifactRepository;
        this.approvalRepository = approvalRepository;
        this.patchRepository = patchRepository;
        this.sanitizer = sanitizer;
        this.validator = validator;
        this.toolRegistry = toolRegistry;
        this.heuristicProvider = heuristicProvider;
        this.geminiProvider = geminiProvider;
        this.sandboxTestRunner = sandboxTestRunner;
        this.patchProposalService = patchProposalService;
        this.repoContextService = repoContextService;
        this.gitWorkspaceService = gitWorkspaceService;
        this.pullRequestAdapter = pullRequestAdapter;
        this.backendTicketClient = backendTicketClient;
        this.emailNotificationClient = emailNotificationClient;
        this.kafkaPublisher = kafkaPublisher;
        this.objectMapper = objectMapper;
        this.aiEnabled = aiEnabled;
        this.requireCanonicalTicket = requireCanonicalTicket;
        this.autoResolveLowRisk = autoResolveLowRisk;
        this.lowRiskConfidenceThreshold = lowRiskConfidenceThreshold;
        this.configuredProvider = configuredProvider;
        this.promptVersion = promptVersion;
        this.adminEmail = adminEmail;
    }

    public TicketAiRun createPendingRun(Long ticketId, StartAiRunRequest req, String actorEmail) {
        if (!aiEnabled) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI execution is currently disabled");
        }
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "AI run request payload is required");
        }
        if (req.idempotencyKey() != null && !req.idempotencyKey().isBlank()) {
            var existing = runRepository.findFirstByTicketIdAndIdempotencyKey(ticketId, req.idempotencyKey().trim());
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        if (runRepository.existsByTicketIdAndStatusIn(ticketId, ACTIVE_STATUSES)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An active AI analysis run is already in progress for this ticket");
        }

        TicketAiRun run = new TicketAiRun();
        run.setTicketId(ticketId);
        run.setTicketCode(req.ticketCode());
        run.setStatus("PENDING");
        run.setRunType("AUTONOMOUS_TRIAGE_AND_PATCH");
        run.setPromptVersion(promptVersion);
        run.setIdempotencyKey(req.idempotencyKey() != null ? req.idempotencyKey().trim() : null);
        run.setRequestedBy(actorEmail != null ? actorEmail : req.requestedBy());
        AiProvider provider = resolveProvider();
        run.setModelName(provider.modelName());
        run.setModelVersion(provider.providerName() + "-" + promptVersion);
        run = runRepository.save(run);

        recordEvent(run.getId(), "AI_REQUESTED", "AI run queued with status=PENDING", null);
        kafkaPublisher.publish("requested", ticketId, run.getId(), run.getStatus(), null);
        return run;
    }

    @Async
    public CompletableFuture<TicketAiRun> executeRunAsync(Long runId, StartAiRunRequest req, String bearerToken) {
        TicketAiRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI run not found"));
        return CompletableFuture.completedFuture(executeRun(run, req, bearerToken));
    }

    public TicketAiRun startRun(Long ticketId, StartAiRunRequest req, String actorEmail, String bearerToken) {
        TicketAiRun run = createPendingRun(ticketId, req, actorEmail);
        if (!"PENDING".equals(run.getStatus())) {
            return run; // Idempotent replay of already-executed run
        }
        return executeRun(run, req, bearerToken);
    }

    /**
     * Executes the AI run without holding any database transaction open during model calls,
     * Git worktree operations, or sandbox test execution.
     */
    private TicketAiRun executeRun(TicketAiRun run, StartAiRunRequest req, String bearerToken) {
        Long ticketId = run.getTicketId();
        Map<String, Object> canonical = backendTicketClient.fetchTicketByCode(req.ticketCode(), bearerToken).orElse(null);
        if (requireCanonicalTicket && canonical == null) {
            return failRun(run, "Canonical ticket could not be retrieved from go-seek-backend");
        }

        String effectiveTitle = canonical != null && canonical.get("title") != null
                ? String.valueOf(canonical.get("title")) : req.title();
        String effectiveDescription = canonical != null && canonical.get("description") != null
                ? String.valueOf(canonical.get("description")) : req.description();
        String effectiveSource = canonical != null && canonical.get("appSource") != null
                ? String.valueOf(canonical.get("appSource")) : req.appSource();
        String effectivePriority = canonical != null && canonical.get("priority") != null
                ? String.valueOf(canonical.get("priority")) : req.priority();
        String effectiveSystemInfo = canonical != null && canonical.get("systemInfo") != null
                ? String.valueOf(canonical.get("systemInfo")) : req.systemInfo();
        String reporterEmail = canonical != null && canonical.get("userEmail") != null
                ? String.valueOf(canonical.get("userEmail")) : null;

        if (effectiveTitle == null || effectiveTitle.isBlank()) {
            return failRun(run, "Ticket title is required for AI analysis");
        }

        run.setStatus("ANALYZING");
        run.setStartedAt(Instant.now());
        run = runRepository.save(run);

        AiProvider provider = resolveProvider();
        log.info("[AI-AGENT] Run #{} (ticket={}) started with provider={} model={}",
                run.getId(), req.ticketCode(), provider.providerName(), provider.modelName());
        recordEvent(run.getId(), "AI_STARTED", "AI triage started using provider=" + provider.providerName()
                + " model=" + provider.modelName(), null);
        kafkaPublisher.publish("started", ticketId, run.getId(), run.getStatus(), null);

        recordEvent(run.getId(), "TICKET_CONTEXT_LOADED",
                canonical != null
                        ? "Loaded canonical ticket from go-seek-backend (" + effectiveSource + ", priority=" + effectivePriority + ")"
                        : "Using submitted ticket payload (" + effectiveSource + ", priority=" + effectivePriority + ")",
                null);

        boolean injectionDetected = sanitizer.containsPromptInjection(effectiveTitle)
                || sanitizer.containsPromptInjection(effectiveDescription)
                || sanitizer.containsPromptInjection(effectiveSystemInfo);
        if (injectionDetected) {
            recordEvent(run.getId(), "PROMPT_INJECTION_FLAGGED",
                    "Potential prompt-injection pattern detected in ticket input; isolated as untrusted data.", null);
        }

        List<Map<String, Object>> similarTickets = (req.similarTickets() != null && !req.similarTickets().isEmpty())
                ? req.similarTickets()
                : backendTicketClient.fetchSimilarTickets(effectiveSource, bearerToken);

        String targetRepo = repoContextService.inferRepositoryFromSource(effectiveSource);
        List<Map<String, String>> effectiveRunbookHints = req.runbookHints();
        if (effectiveRunbookHints == null || effectiveRunbookHints.isEmpty()) {
            Map<String, String> snippets = repoContextService.discoverRelevantSnippets(
                    targetRepo, effectiveTitle + " " + effectiveDescription);
            if (!snippets.isEmpty()) {
                effectiveRunbookHints = snippets.entrySet().stream()
                        .map(e -> Map.of("file", targetRepo + "/" + e.getKey(), "snippet", e.getValue()))
                        .toList();
            }
            recordEvent(run.getId(), "REPO_CONTEXT_SCANNED",
                    "Scanned target repository '" + targetRepo + "'; attached "
                            + (effectiveRunbookHints == null ? 0 : effectiveRunbookHints.size()) + " file snippet(s).",
                    null);
        }

        AnalyzeTicketRequest sanitizedRequest = new AnalyzeTicketRequest(
                req.ticketCode(),
                effectiveSource,
                sanitizer.sanitize(effectiveTitle),
                sanitizer.sanitize(effectiveDescription),
                effectivePriority,
                sanitizer.sanitize(effectiveSystemInfo),
                similarTickets,
                effectiveRunbookHints,
                req.serviceHealth()
        );

        toolRegistry.invokeReadOnlyTool("read_ticket", sanitizedRequest);
        toolRegistry.invokeReadOnlyTool("read_sanitized_diagnostics", sanitizedRequest);

        Path repoRoot = null;
        Path activeWorktreeDir = null;
        try {
            log.info("[AI-AGENT] Run #{} calling {} ({})", run.getId(), provider.providerName(), provider.modelName());
            recordEvent(run.getId(), "AI_MODEL_INVOKED",
                    "Requesting diagnosis and code patch from " + provider.providerName() + " (" + provider.modelName() + ")", null);
            AiStructuredOutput output = provider.analyze(sanitizedRequest);
            run.setModelName(provider.modelName());
            validator.validate(output);

            run.setCategory(output.category());
            run.setSeverity(output.severity());
            run.setSummary(output.summary());
            run.setDiagnosis(output.diagnosis());
            run.setRecommendation(String.join("\n", output.recommendedActions() == null ? List.of() : output.recommendedActions()));
            run.setMissingInformationJson(writeJson(output.missingInformation()));
            run.setRecommendedActionsJson(writeJson(output.recommendedActions()));
            run.setTestPlanJson(writeJson(output.testPlan()));
            run.setConfidenceScore(output.confidenceScore());
            run.setRiskLevel(output.riskLevel());
            run.setRequiresHumanApproval(!"LOW".equalsIgnoreCase(output.riskLevel()) || !autoResolveLowRisk);

            recordEvent(run.getId(), "AI_DIAGNOSED",
                    "Diagnosis completed: category=" + output.category() + ", risk=" + output.riskLevel(), null);
            kafkaPublisher.publish("diagnosed", ticketId, run.getId(), "DIAGNOSED", null);

            if (output.patchProposal() != null && output.patchProposal().unifiedDiff() != null
                    && !output.patchProposal().unifiedDiff().isBlank()) {
                recordEvent(run.getId(), "AI_PATCH_PROPOSED",
                        "Generating patch on isolated branch for repository "
                                + (output.patchProposal().repository() != null ? output.patchProposal().repository() : targetRepo),
                        null);
                var wt = applyProposedPatch(run, output.patchProposal(), targetRepo);
                repoRoot = wt.repoRoot();
                activeWorktreeDir = wt.worktreeDir();
            } else {
                recordEvent(run.getId(), "AI_NO_PATCH_NEEDED",
                        "Provider returned diagnosis/recommendations without code diff.", null);
            }

            if (output.testPlan() != null && !output.testPlan().isEmpty()) {
                run.setStatus("TESTING");
                runRepository.save(run);
                log.info("[AI-AGENT] Run #{} executing {} allowlisted test(s)", run.getId(), output.testPlan().size());
                recordEvent(run.getId(), "AI_TESTING_STARTED",
                        "Running " + output.testPlan().size() + " allowlisted test-plan check(s)...", null);
                Path testTarget = activeWorktreeDir != null
                        ? activeWorktreeDir
                        : repoContextService.resolveRepoRoot(run.getRepositoryName() != null ? run.getRepositoryName() : targetRepo);
                executeTestPlan(run.getId(), output.testPlan(), testTarget);
                recordEvent(run.getId(), "AI_TESTING_COMPLETED",
                        "Executed " + output.testPlan().size() + " allowlisted test-plan check(s).", null);
                kafkaPublisher.publish("testing", ticketId, run.getId(), "TESTING", null);
            }

            String checksum = saveEvidenceArtifact(run, output);

            boolean needsInfo = output.missingInformation() != null && !output.missingInformation().isEmpty();
            if (!needsInfo && canAutoResolve(output, run.getId())) {
                run.setStatus("VERIFIED");
                runRepository.save(run);
                return resolveInternal(run, new ResolveRequest(null, reporterEmail, "Auto-resolved low-risk verified ticket"),
                        "ai-ticket-agent", bearerToken, true);
            }

            run.setStatus(needsInfo ? "NEEDS_INFORMATION" : "APPROVAL_REQUIRED");
            run.setCompletedAt(Instant.now());
            run = runRepository.save(run);

            recordEvent(run.getId(), "AI_APPROVAL_REQUIRED",
                    "Run finished with status=" + run.getStatus() + ". Human review required.", null);
            kafkaPublisher.publish("approval_required", ticketId, run.getId(), run.getStatus(), checksum);
            notifyAdminApprovalRequired(run);
            return run;
        } catch (Exception ex) {
            return failRun(run, ex.getMessage());
        } finally {
            if (activeWorktreeDir != null) {
                gitWorkspaceService.cleanupWorktree(repoRoot, activeWorktreeDir);
            }
        }
    }

    private TicketAiRun failRun(TicketAiRun run, String message) {
        run.setStatus("FAILED");
        run.setErrorMessage(message);
        run.setCompletedAt(Instant.now());
        run = runRepository.save(run);
        recordEvent(run.getId(), "AI_FAILED", "AI analysis failed: " + message, null);
        kafkaPublisher.publish("failed", run.getTicketId(), run.getId(), run.getStatus(), null);
        return run;
    }

    private GitWorkspaceService.WorktreeApplyResult applyProposedPatch(
            TicketAiRun run,
            AiStructuredOutput.PatchProposal proposal,
            String fallbackRepo) {
        String effectiveRepo = (proposal.repository() != null && !proposal.repository().isBlank())
                ? proposal.repository().trim()
                : fallbackRepo;
        String branch = (proposal.branchName() != null && !proposal.branchName().isBlank())
                ? proposal.branchName().trim()
                : ("ai/fix-" + (run.getTicketCode() != null ? run.getTicketCode().toLowerCase() : run.getTicketId()));

        Path repoRoot = repoContextService.resolveRepoRoot(effectiveRepo);
        var wtResult = gitWorkspaceService.applyPatchInIsolatedWorktree(
                repoRoot,
                branch,
                proposal.unifiedDiff(),
                "fix(" + (run.getTicketCode() != null ? run.getTicketCode() : run.getTicketId()) + "): " + run.getSummary(),
                pullRequestAdapter.isGitHubConfigured()
        );

        var prResult = pullRequestAdapter.createOrRecordLocalArtifact(
                effectiveRepo,
                branch,
                "[AI] " + (run.getTicketCode() != null ? run.getTicketCode() : "Ticket #" + run.getTicketId()) + ": " + run.getSummary(),
                run.getDiagnosis(),
                wtResult.pushed()
        );

        TicketAiPatch savedPatch = patchProposalService.recordPatchProposal(
                run.getId(),
                effectiveRepo,
                branch,
                wtResult.baseCommitSha(),
                wtResult.commitSha(),
                proposal.unifiedDiff(),
                proposal.changedFiles(),
                proposal.explanation(),
                prResult.pullRequestUrl()
        );

        run.setRepositoryName(effectiveRepo);
        run.setBranchName(branch);
        run.setCommitSha(wtResult.commitSha());
        run.setStatus("CODE_GENERATED");
        runRepository.save(run);

        recordEvent(run.getId(), "AI_CODE_GENERATED",
                "Patch recorded (checksum=" + savedPatch.getPatchChecksum() + ", worktreeApplied=" + wtResult.applied()
                        + ", prStatus=" + prResult.status() + ")",
                null);
        kafkaPublisher.publish("code_generated", run.getTicketId(), run.getId(), "CODE_GENERATED", savedPatch.getPatchChecksum());
        return wtResult;
    }

    private boolean canAutoResolve(AiStructuredOutput output, Long runId) {
        if (!autoResolveLowRisk) {
            return false;
        }
        if (!"LOW".equalsIgnoreCase(output.riskLevel())) {
            return false;
        }
        if (output.confidenceScore() < lowRiskConfidenceThreshold) {
            return false;
        }
        List<TicketTestRun> testRuns = testRunRepository.findByAiRunIdOrderByIdAsc(runId);
        return !testRuns.isEmpty() && testRuns.stream().allMatch(t -> "PASS".equals(t.getStatus()));
    }

    public List<TicketAiRun> listAllRuns(String status) {
        if (status != null && !status.isBlank()) {
            return runRepository.findByStatusOrderByCreatedAtDesc(status.trim().toUpperCase());
        }
        return runRepository.findAllByOrderByCreatedAtDesc();
    }

    private void notifyAdminApprovalRequired(TicketAiRun run) {
        if (adminEmail == null || adminEmail.isBlank()) {
            return;
        }
        String risk = run.getRiskLevel() != null ? run.getRiskLevel() : "MEDIUM";
        String ticketRef = run.getTicketCode() != null ? run.getTicketCode() : ("#" + run.getTicketId());
        String subject = "[AI Agent Approval Required] " + risk + " risk — " + ticketRef;
        StringBuilder body = new StringBuilder();
        body.append("Hello Admin,\n\n")
                .append("An AI resolution run requires your review & approval in the Admin Panel.\n\n")
                .append("Ticket: ").append(ticketRef).append("\n")
                .append("Run ID: ").append(run.getId()).append("\n")
                .append("Status: ").append(run.getStatus()).append("\n")
                .append("Risk Level: ").append(risk).append("\n")
                .append("Category: ").append(run.getCategory()).append("\n")
                .append("Summary: ").append(run.getSummary()).append("\n")
                .append("Diagnosis: ").append(run.getDiagnosis()).append("\n");
        if (run.getBranchName() != null && !run.getBranchName().isBlank()) {
            body.append("Isolated Branch: ").append(run.getBranchName())
                    .append(" (repo: ").append(run.getRepositoryName()).append(")\n");
        }
        body.append("\nPlease open the Admin Panel -> AI Approvals to inspect the diff, test results, and Approve or Reject.\n");
        emailNotificationClient.sendNotification(adminEmail, subject, body.toString(), ticketRef);
    }

    public List<TicketAiRun> listRuns(Long ticketId) {
        return runRepository.findByTicketIdOrderByCreatedAtDesc(ticketId);
    }

    public TicketAiRun getRun(Long ticketId, Long runId) {
        return runRepository.findByIdAndTicketId(runId, ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI run not found"));
    }

    public List<TicketAiEvent> getEvents(Long ticketId, Long runId) {
        getRun(ticketId, runId);
        return eventRepository.findByAiRunIdOrderByCreatedAtAscIdAsc(runId);
    }

    public List<TicketAiArtifact> getArtifacts(Long ticketId, Long runId) {
        getRun(ticketId, runId);
        return artifactRepository.findByAiRunIdOrderByIdAsc(runId);
    }

    public List<TicketTestRun> getTestRuns(Long ticketId, Long runId) {
        getRun(ticketId, runId);
        return testRunRepository.findByAiRunIdOrderByIdAsc(runId);
    }

    public TicketTestRun getTestRunLogs(Long ticketId, Long runId, Long testRunId) {
        getRun(ticketId, runId);
        return testRunRepository.findById(testRunId)
                .filter(t -> t.getAiRunId().equals(runId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Test run not found"));
    }

    public TicketAiPatch getPatch(Long ticketId, Long runId) {
        getRun(ticketId, runId);
        return patchRepository.findFirstByAiRunIdOrderByCreatedAtDesc(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No code patch generated for this AI run"));
    }

    public TicketAiRun approveRun(Long ticketId, Long runId, ApprovalRequest req, String reviewerEmail) {
        TicketAiRun run = getRun(ticketId, runId);
        if ("CANCELLED".equals(run.getStatus()) || "FAILED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot approve a " + run.getStatus() + " AI run");
        }
        run.setStatus("APPROVED");
        run = runRepository.save(run);

        TicketApproval approval = new TicketApproval();
        approval.setTicketId(ticketId);
        approval.setAiRunId(runId);
        approval.setReviewerEmail(resolveReviewer(req != null ? req.reviewerEmail() : null, reviewerEmail));
        approval.setDecision("APPROVED");
        approval.setComment(req != null ? req.comment() : null);
        approvalRepository.save(approval);

        recordEvent(runId, "AI_APPROVED", "Approved by " + approval.getReviewerEmail(), null);
        kafkaPublisher.publish("approved", ticketId, runId, run.getStatus(), null);
        return run;
    }

    public TicketAiRun rejectRun(Long ticketId, Long runId, ApprovalRequest req, String reviewerEmail) {
        TicketAiRun run = getRun(ticketId, runId);
        if ("CANCELLED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot reject a cancelled AI run");
        }
        run.setStatus("REJECTED");
        run = runRepository.save(run);

        TicketApproval approval = new TicketApproval();
        approval.setTicketId(ticketId);
        approval.setAiRunId(runId);
        approval.setReviewerEmail(resolveReviewer(req != null ? req.reviewerEmail() : null, reviewerEmail));
        approval.setDecision("REJECTED");
        approval.setComment(req != null ? req.comment() : null);
        approvalRepository.save(approval);

        recordEvent(runId, "AI_REJECTED", "Rejected by " + approval.getReviewerEmail(), null);
        kafkaPublisher.publish("rejected", ticketId, runId, run.getStatus(), null);
        return run;
    }

    public TicketAiRun verifyRun(Long ticketId, Long runId, String actorEmail) {
        TicketAiRun run = getRun(ticketId, runId);
        if ("CANCELLED".equals(run.getStatus()) || "REJECTED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot verify a " + run.getStatus() + " AI run");
        }
        List<AiStructuredOutput.TestPlanItem> plan = parseTestPlan(run.getTestPlanJson());
        if (!plan.isEmpty()) {
            executeTestPlan(runId, plan, null);
        }

        List<TicketTestRun> testRuns = testRunRepository.findByAiRunIdOrderByIdAsc(runId);
        boolean hasAnyTest = !testRuns.isEmpty();
        boolean allStrictlyPassed = hasAnyTest && testRuns.stream().allMatch(t -> "PASS".equals(t.getStatus()));

        if ("APPROVED".equals(run.getStatus()) && allStrictlyPassed) {
            run.setStatus("VERIFIED");
            run = runRepository.save(run);
            recordEvent(runId, "AI_VERIFIED", "All verification tests PASSED; status=VERIFIED by " + actorEmail, null);
        } else {
            recordEvent(runId, "AI_VERIFICATION_INCOMPLETE",
                    "Verification did not reach PASS on all tests (skipped/failed/timed out); status remains " + run.getStatus(),
                    null);
        }
        return run;
    }

    public TicketAiRun resolveRun(Long ticketId, Long runId, ResolveRequest req, String actorEmail, String bearerToken) {
        TicketAiRun run = getRun(ticketId, runId);
        if (!"APPROVED".equals(run.getStatus()) && !"VERIFIED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Ticket resolution requires an APPROVED or VERIFIED AI run");
        }

        List<TicketTestRun> testRuns = testRunRepository.findByAiRunIdOrderByIdAsc(runId);
        List<AiStructuredOutput.TestPlanItem> plannedTests = parseTestPlan(run.getTestPlanJson());
        if (!plannedTests.isEmpty() && testRuns.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot resolve ticket: planned verification tests have not been executed");
        }
        if (!testRuns.isEmpty() && !testRuns.stream().allMatch(t -> "PASS".equals(t.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot resolve ticket: all verification tests must have status PASS (skipped, failed, or timed out tests are not allowed)");
        }
        return resolveInternal(run, req, actorEmail, bearerToken, false);
    }

    private TicketAiRun resolveInternal(
            TicketAiRun run,
            ResolveRequest req,
            String actorEmail,
            String bearerToken,
            boolean isAutoResolve) {
        String resolvedVersion = req != null ? req.resolvedVersion() : null;
        boolean updated = backendTicketClient.updateTicketStatus(run.getTicketId(), "RESOLVED", resolvedVersion, bearerToken);
        if (!updated && requireCanonicalTicket) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Failed to update canonical ticket status in go-seek-backend");
        }

        if (req != null && req.reporterEmail() != null && !req.reporterEmail().isBlank()) {
            String code = run.getTicketCode() != null ? run.getTicketCode() : ("#" + run.getTicketId());
            boolean sent = emailNotificationClient.sendNotification(
                    req.reporterEmail(),
                    "Ticket Resolved: " + code,
                    "Your issue " + code + " has been reviewed, verified, and marked RESOLVED."
                            + (resolvedVersion != null && !resolvedVersion.isBlank() ? " Version: " + resolvedVersion : ""),
                    code
            );
            if (!sent) {
                recordEvent(run.getId(), "AI_NOTIFICATION_FAILED", "Reporter notification failed via email-service", null);
            }
        }

        Instant now = Instant.now();
        run.setStatus("RESOLVED");
        run.setResolvedAt(now);
        run.setCompletedAt(now);
        run = runRepository.save(run);
        recordEvent(run.getId(), isAutoResolve ? "AI_AUTO_RESOLVED" : "AI_RESOLVED",
                "Resolved by " + actorEmail, null);
        kafkaPublisher.publish("completed", run.getTicketId(), run.getId(), run.getStatus(), null);
        return run;
    }

    public TicketAiRun reopenRun(Long ticketId, Long runId, ReopenRequest req, String actorEmail, String bearerToken) {
        TicketAiRun run = getRun(ticketId, runId);
        run.setStatus("REOPENED");
        run = runRepository.save(run);
        backendTicketClient.updateTicketStatus(ticketId, "OPEN", null, bearerToken);
        recordEvent(runId, "AI_REOPENED",
                "Reopened by " + actorEmail + ": " + (req != null && req.reason() != null ? req.reason() : "Recurrence reported"),
                null);
        kafkaPublisher.publish("reopened", ticketId, runId, run.getStatus(), null);
        return run;
    }

    public TicketAiRun cancelRun(Long ticketId, Long runId, String actorEmail) {
        TicketAiRun run = getRun(ticketId, runId);
        if ("APPROVED".equals(run.getStatus()) || "REJECTED".equals(run.getStatus()) || "RESOLVED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot cancel a finalized AI run");
        }
        run.setStatus("CANCELLED");
        run.setCompletedAt(Instant.now());
        run = runRepository.save(run);
        recordEvent(runId, "AI_CANCELLED", "Cancelled by " + (actorEmail != null ? actorEmail : "admin"), null);
        return run;
    }

    public TicketAiRun retryRun(Long ticketId, Long runId, StartAiRunRequest req, String actorEmail, String bearerToken) {
        return retryRun(ticketId, runId, req, actorEmail, bearerToken, null);
    }

    public TicketAiRun retryRun(
            Long ticketId,
            Long runId,
            StartAiRunRequest req,
            String actorEmail,
            String bearerToken,
            String additionalInfo) {
        TicketAiRun previous = getRun(ticketId, runId);
        if (ACTIVE_STATUSES.contains(previous.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot retry while run is active");
        }
        String extra = additionalInfo == null ? "" : additionalInfo.trim();
        if (!extra.isBlank()) {
            recordEvent(runId, "ADMIN_INFO_PROVIDED",
                    "Admin provided additional information: " + (extra.length() > 300 ? extra.substring(0, 300) + "..." : extra),
                    null);
        } else {
            recordEvent(runId, "AI_RETRY_REQUESTED", "Retry requested by " + (actorEmail != null ? actorEmail : "admin"), null);
        }

        String baseTitle = (req != null && req.title() != null && !req.title().isBlank())
                ? req.title()
                : (previous.getSummary() != null && !previous.getSummary().isBlank()
                        ? previous.getSummary()
                        : "Ticket " + (previous.getTicketCode() != null ? previous.getTicketCode() : "#" + ticketId));
        String baseDesc = (req != null && req.description() != null && !req.description().isBlank())
                ? req.description()
                : (previous.getDiagnosis() != null ? previous.getDiagnosis() : baseTitle);
        if (!extra.isBlank()) {
            baseDesc = baseDesc + "\n\nAdditional Admin Context:\n" + extra;
        }
        StartAiRunRequest effectiveReq = new StartAiRunRequest(
                (req != null && req.ticketCode() != null && !req.ticketCode().isBlank()) ? req.ticketCode() : previous.getTicketCode(),
                (req != null && req.appSource() != null && !req.appSource().isBlank()) ? req.appSource() : previous.getRepositoryName(),
                baseTitle,
                baseDesc,
                req != null ? req.priority() : "MEDIUM",
                req != null ? req.systemInfo() : null,
                (req != null && req.idempotencyKey() != null && !req.idempotencyKey().isBlank())
                        ? req.idempotencyKey()
                        : ("retry-" + runId + "-" + System.currentTimeMillis()),
                (req != null && req.requestedBy() != null && !req.requestedBy().isBlank()) ? req.requestedBy() : actorEmail,
                req != null ? req.similarTickets() : null,
                req != null ? req.runbookHints() : null,
                req != null ? req.serviceHealth() : null
        );
        return startRun(ticketId, effectiveReq, actorEmail, bearerToken);
    }

    public TicketApproval addFeedback(Long ticketId, FeedbackRequest req, String actorEmail) {
        if (req == null || req.runId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "runId is required");
        }
        getRun(ticketId, req.runId());
        TicketApproval feedback = new TicketApproval();
        feedback.setTicketId(ticketId);
        feedback.setAiRunId(req.runId());
        feedback.setReviewerEmail(resolveReviewer(req.reviewerEmail(), actorEmail));
        feedback.setDecision("FEEDBACK");
        feedback.setComment(req.comment());
        TicketApproval saved = approvalRepository.save(feedback);
        recordEvent(req.runId(), "AI_FEEDBACK", "Reviewer feedback recorded by " + saved.getReviewerEmail(), null);
        return saved;
    }

    private void executeTestPlan(Long runId, List<AiStructuredOutput.TestPlanItem> testPlan, Path worktreeDir) {
        for (var item : testPlan) {
            var result = sandboxTestRunner.runAllowlistedTest(item.testKey(), worktreeDir);
            TicketTestRun tr = new TicketTestRun();
            tr.setAiRunId(runId);
            tr.setTestType(result.testType());
            tr.setCommandKey(result.commandKey());
            tr.setStatus(result.status());
            tr.setExitCode(result.exitCode());
            tr.setCleanupSuccess(result.cleanupSuccess());
            tr.setCommitSha(result.commitSha());
            tr.setDurationMs(result.durationMs());
            tr.setSummary(result.summary());
            tr.setStdoutLog(result.stdoutLog());
            tr.setStderrLog(result.stderrLog());
            tr.setLogsReference(result.logsReference());
            tr.setStartedAt(result.startedAt());
            tr.setCompletedAt(result.completedAt());
            testRunRepository.save(tr);
        }
    }

    private List<AiStructuredOutput.TestPlanItem> parseTestPlan(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(
                    json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, AiStructuredOutput.TestPlanItem.class)
            );
        } catch (Exception ex) {
            return List.of();
        }
    }

    private AiProvider resolveProvider() {
        if ("gemini".equalsIgnoreCase(configuredProvider) && geminiProvider.isConfigured()) {
            return geminiProvider;
        }
        return heuristicProvider;
    }

    private void recordEvent(Long aiRunId, String type, String message, String metadataJson) {
        TicketAiEvent ev = new TicketAiEvent();
        ev.setAiRunId(aiRunId);
        ev.setEventType(type);
        ev.setMessage(message);
        ev.setMetadataJson(metadataJson);
        eventRepository.save(ev);
    }

    private String saveEvidenceArtifact(TicketAiRun run, AiStructuredOutput output) {
        String json = writeJson(output);
        String checksum = sha256Hex(json);
        TicketAiArtifact artifact = new TicketAiArtifact();
        artifact.setAiRunId(run.getId());
        artifact.setArtifactType("EVIDENCE_REPORT");
        artifact.setFileName("ai-diagnosis-run-" + run.getId() + ".json");
        artifact.setStorageReference("inline://ticket-ai-runs/" + run.getId() + "/evidence.json");
        artifact.setChecksum(checksum);
        artifactRepository.save(artifact);
        return checksum;
    }

    private String resolveReviewer(String fromReq, String fromAuth) {
        if (fromAuth != null && !fromAuth.isBlank()) return fromAuth.trim();
        if (fromReq != null && !fromReq.isBlank()) return fromReq.trim();
        return "admin";
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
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
