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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Service
public class TicketAiOrchestratorService {

    private static final Logger log = LoggerFactory.getLogger(TicketAiOrchestratorService.class);

    public static final Set<String> ACTIVE_STATUSES = Set.of(
            "PENDING",
            "UNDERSTANDING_TICKET",
            "CLONING_REPOS",
            "GENERATING_CHANGES",
            "PUSHING_BRANCH",
            "ANALYZING",
            "CODE_GENERATED",
            "TESTING",
            "MERGING",
            "DEPLOYING"
    );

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
    private final AgentCodePlannerService agentCodePlannerService;
    private final RepoSandboxService repoSandboxService;
    private final SandboxTestRunner sandboxTestRunner;
    private final PatchProposalService patchProposalService;
    private final RepoContextService repoContextService;
    private final GitWorkspaceService gitWorkspaceService;
    private final PullRequestAdapter pullRequestAdapter;
    private final DeploymentVerificationService deploymentVerificationService;
    private final BackendTicketClient backendTicketClient;
    private final EmailNotificationClient emailNotificationClient;
    private final AiKafkaEventPublisher kafkaPublisher;
    private final ObjectMapper objectMapper;
    private final boolean aiEnabled;
    private final boolean sandboxEnabled;
    private final boolean requireCanonicalTicket;
    private final boolean autoResolveLowRisk;
    private final double lowRiskConfidenceThreshold;
    private final String configuredProvider;
    private final String promptVersion;
    private final String adminEmail;

    @Autowired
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
            AgentCodePlannerService agentCodePlannerService,
            RepoSandboxService repoSandboxService,
            SandboxTestRunner sandboxTestRunner,
            PatchProposalService patchProposalService,
            RepoContextService repoContextService,
            GitWorkspaceService gitWorkspaceService,
            PullRequestAdapter pullRequestAdapter,
            DeploymentVerificationService deploymentVerificationService,
            BackendTicketClient backendTicketClient,
            EmailNotificationClient emailNotificationClient,
            AiKafkaEventPublisher kafkaPublisher,
            ObjectMapper objectMapper,
            @Value("${app.ai.enabled:true}") boolean aiEnabled,
            @Value("${app.ai.sandbox.enabled:false}") boolean sandboxEnabled,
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
        this.agentCodePlannerService = agentCodePlannerService;
        this.repoSandboxService = repoSandboxService;
        this.sandboxTestRunner = sandboxTestRunner;
        this.patchProposalService = patchProposalService;
        this.repoContextService = repoContextService;
        this.gitWorkspaceService = gitWorkspaceService;
        this.pullRequestAdapter = pullRequestAdapter;
        this.deploymentVerificationService = deploymentVerificationService;
        this.backendTicketClient = backendTicketClient;
        this.emailNotificationClient = emailNotificationClient;
        this.kafkaPublisher = kafkaPublisher;
        this.objectMapper = objectMapper;
        this.aiEnabled = aiEnabled;
        this.sandboxEnabled = sandboxEnabled;
        this.requireCanonicalTicket = requireCanonicalTicket;
        this.autoResolveLowRisk = autoResolveLowRisk;
        this.lowRiskConfidenceThreshold = lowRiskConfidenceThreshold;
        this.configuredProvider = configuredProvider;
        this.promptVersion = promptVersion;
        this.adminEmail = adminEmail;
    }

    public TicketAiRun createPendingRun(Long ticketId, StartAiRunRequest req, String actorEmail) {
        return createPendingRun(ticketId, req, actorEmail, null);
    }

    public TicketAiRun createPendingRun(Long ticketId, StartAiRunRequest req, String actorEmail, String adminContext) {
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
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "An active AI run is already in progress for this ticket");
        }

        TicketAiRun run = new TicketAiRun();
        run.setTicketId(ticketId);
        run.setTicketCode(req.ticketCode());
        run.setStatus("PENDING");
        run.setRunType("AUTONOMOUS_CLONE_BRANCH_PR");
        run.setPromptVersion(promptVersion);
        run.setIdempotencyKey(req.idempotencyKey() != null ? req.idempotencyKey().trim() : null);
        run.setRequestedBy(actorEmail != null ? actorEmail : req.requestedBy());
        if (adminContext != null && !adminContext.isBlank()) {
            run.setAdminContext(adminContext.trim());
        }
        AiProvider provider = resolveProvider();
        run.setModelName(provider.modelName());
        run.setModelVersion(provider.providerName() + "-" + promptVersion);
        run = runRepository.save(run);

        recordEvent(run.getId(), "AI_REQUESTED", "AI run queued by Admin with status=PENDING", null);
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
        return startRun(ticketId, req, actorEmail, bearerToken, null);
    }

    public TicketAiRun startRun(Long ticketId, StartAiRunRequest req, String actorEmail, String bearerToken, String adminContext) {
        TicketAiRun run = createPendingRun(ticketId, req, actorEmail, adminContext);
        if (!"PENDING".equals(run.getStatus())) {
            return run;
        }
        return executeRun(run, req, bearerToken);
    }

    private TicketAiRun executeRun(TicketAiRun run, StartAiRunRequest req, String bearerToken) {
        Long ticketId = run.getTicketId();
        Map<String, Object> canonical = backendTicketClient.fetchTicketByCode(req.ticketCode(), bearerToken).orElse(null);
        if (requireCanonicalTicket && canonical == null) {
            return failRun(run, "Canonical ticket could not be retrieved from go-seek-backend");
        }
        if (canonical != null && canonical.get("status") != null) {
            String canonicalStatus = String.valueOf(canonical.get("status")).trim().toUpperCase();
            if ("RESOLVED".equals(canonicalStatus) || "CLOSED".equals(canonicalStatus)) {
                return failRun(run, "Ticket is already " + canonicalStatus + ". Reopen the ticket before running AI Fix again.");
            }
        }

        String effectiveCode = canonical != null && canonical.get("ticketCode") != null
                ? String.valueOf(canonical.get("ticketCode"))
                : (req.ticketCode() != null ? req.ticketCode() : "TCK-" + ticketId);
        run.setTicketCode(effectiveCode);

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

        AiProvider provider = resolveProvider();
        run.setStatus("ANALYZING");
        run.setStartedAt(Instant.now());
        run = runRepository.save(run);

        log.info("[AI-AGENT] Run #{} (ticket={}) started with provider={} model={}",
                run.getId(), effectiveCode, provider.providerName(), provider.modelName());
        recordEvent(run.getId(), "AI_STARTED",
                "AI workflow started using provider=" + provider.providerName() + " model=" + provider.modelName(), null);
        kafkaPublisher.publish("started", ticketId, run.getId(), run.getStatus(), null);

        recordEvent(run.getId(), "TICKET_IDENTIFIED",
                canonical != null
                        ? "Loaded canonical ticket " + effectiveCode + " from go-seek-backend (source=" + effectiveSource + ", priority=" + effectivePriority + ")"
                        : "Loaded ticket " + effectiveCode + " payload (source=" + effectiveSource + ", priority=" + effectivePriority + ")",
                null);

        boolean injectionDetected = sanitizer.containsPromptInjection(effectiveTitle)
                || sanitizer.containsPromptInjection(effectiveDescription)
                || sanitizer.containsPromptInjection(effectiveSystemInfo);
        if (injectionDetected) {
            recordEvent(run.getId(), "PROMPT_INJECTION_FLAGGED",
                    "Potential prompt-injection pattern detected in ticket input; isolated as untrusted data.", null);
        }

        if ("gemini".equalsIgnoreCase(configuredProvider) && agentCodePlannerService.isLlmReady()) {
            return executeAutonomousMultiRepoWorkflow(
                    run,
                    effectiveCode,
                    effectiveTitle,
                    effectiveDescription,
                    effectiveSource,
                    effectivePriority,
                    effectiveSystemInfo);
        }

        return executeHeuristicWorkflow(
                run,
                req,
                provider,
                effectiveTitle,
                effectiveDescription,
                effectiveSource,
                effectivePriority,
                effectiveSystemInfo,
                reporterEmail,
                bearerToken);
    }

    /**
     * Full 8-step autonomous workflow:
     * 1. Understand ticket & batch all clarifying queries at once (NEEDS_INFORMATION) if ambiguous
     * 2. Clone all configured repositories into disposable sandbox with GITHUB_TOKEN credentials
     * 3. Inspect codebase & generate REPLACE/CREATE edits based on ticket + admin answers
     * 4. Commit & push changes on a new ticket-named branch (ai/<TICKET>-<slug>-r<runId>)
     * 5. Execute tests & GitHub Actions CI verification
     * 6. Open Pull Request(s) and raise Merge Request in Admin Panel (APPROVAL_REQUIRED)
     */
    private TicketAiRun executeAutonomousMultiRepoWorkflow(
            TicketAiRun run,
            String ticketCode,
            String title,
            String description,
            String appSource,
            String priority,
            String systemInfo) {

        RepoSandboxService.SandboxSession sandbox = null;
        try {
            // STEP 1: Identify assigned project repository & check if any clarifications are needed
            run.setStatus("UNDERSTANDING_TICKET");
            run = runRepository.save(run);

            List<String> configuredRepos = repoSandboxService.configuredRepositories();
            String assignedRepo = resolveAssignedRepository(appSource, configuredRepos);
            List<String> targetReposForTicket = List.of(assignedRepo);
            run.setRepositoryName(assignedRepo);
            run = runRepository.save(run);

            recordEvent(run.getId(), "UNDERSTANDING_TICKET",
                    "Analyzing ticket requirements for assigned project '" + assignedRepo + "' (source=" + appSource + ")...", null);

            AgentCodePlannerService.ClarificationCheck check = agentCodePlannerService.checkClarifications(
                    ticketCode, appSource, title, description, priority, systemInfo, run.getAdminContext(), targetReposForTicket);
            run.setModelName(geminiProvider.modelName());

            applyClassificationMetadata(run, check.category(), check.severity(), check.riskLevel(),
                    check.confidenceScore(), check.summary(), check.diagnosis(), List.of());

            boolean hasAdminAnswers = run.getAdminContext() != null && !run.getAdminContext().isBlank();
            if (!hasAdminAnswers && check.needsClarification()
                    && check.questions() != null && !check.questions().isEmpty()) {
                run.setMissingInformationJson(writeJson(check.questions()));
                run.setRequiresHumanApproval(true);
                run.setStatus("NEEDS_INFORMATION");
                run.setCompletedAt(Instant.now());
                run = runRepository.save(run);
                recordEvent(run.getId(), "QUERIES_RAISED",
                        "Raised " + check.questions().size() + " clarifying question(s) together for Admin response.", null);
                notifyAdminApprovalRequired(run);
                return run;
            }

            // STEP 2: Clone ONLY the assigned project repository into disposable sandbox
            if (!pullRequestAdapter.isGitHubConfigured()) {
                return failRun(run, "GITHUB_TOKEN is required to clone repositories and push ticket branches.");
            }
            run.setStatus("CLONING_REPOS");
            run = runRepository.save(run);
            recordEvent(run.getId(), "CLONING_REPOS_STARTED",
                    "Cloning assigned project repository into isolated sandbox: " + assignedRepo, null);

            final Long runId = run.getId();
            sandbox = repoSandboxService.cloneRepositories(runId, targetReposForTicket, msg -> {
                log.info("[AI-AGENT] Run #{} {}", runId, msg);
                recordEvent(runId, "REPO_CLONE", msg, null);
            });

            if (sandbox.repos().isEmpty()) {
                return failRun(run, "Failed to clone assigned repository '" + assignedRepo + "' into sandbox: "
                        + String.join("; ", sandbox.failures()));
            }

            // STEP 3: Inspect cloned repository & generate necessary code changes
            run.setStatus("GENERATING_CHANGES");
            run = runRepository.save(run);

            Map<String, List<String>> fileTrees = new LinkedHashMap<>();
            for (var entry : sandbox.repos().entrySet()) {
                fileTrees.put(entry.getKey(), repoSandboxService.listSourceFiles(entry.getValue()));
            }

            List<AgentCodePlannerService.SelectedFile> selected = agentCodePlannerService.selectFiles(
                    ticketCode, appSource, title, description, run.getAdminContext(), fileTrees);

            List<String> keywords = AgentCodePlannerService.extractKeywords(
                    title + " " + description + " " + (run.getAdminContext() == null ? "" : run.getAdminContext()),
                    check.searchKeywords());

            List<RepoSandboxService.FileContext> fileContexts = loadCandidateFiles(
                    sandbox, fileTrees, selected, targetReposForTicket, appSource,
                    title + " " + description + " " + (run.getAdminContext() == null ? "" : run.getAdminContext()),
                    keywords, 180_000);

            recordEvent(run.getId(), "CODEBASE_INSPECTED",
                    "Inspected " + fileContexts.size() + " relevant source file(s) in assigned repository '"
                            + assignedRepo + "'.", null);

            AgentCodePlannerService.CodeChangePlan plan = agentCodePlannerService.planCodeChanges(
                    ticketCode, appSource, title, description, priority, run.getAdminContext(), fileContexts, List.of());
            run.setModelName(geminiProvider.modelName());

            if (!hasAdminAnswers && plan.needsClarification()
                    && plan.questions() != null && !plan.questions().isEmpty()) {
                applyClassificationMetadata(run, plan.category(), plan.severity(), plan.riskLevel(),
                        plan.confidenceScore(), plan.summary(), plan.diagnosis(), plan.recommendedActions());
                run.setMissingInformationJson(writeJson(plan.questions()));
                run.setRequiresHumanApproval(true);
                run.setStatus("NEEDS_INFORMATION");
                run.setCompletedAt(Instant.now());
                run = runRepository.save(run);
                recordEvent(run.getId(), "QUERIES_RAISED",
                        "Raised " + plan.questions().size() + " code-level clarifying question(s) together for Admin.", null);
                notifyAdminApprovalRequired(run);
                return run;
            }

            List<RepoSandboxService.FileEdit> edits = toSandboxEdits(plan.edits());
            if (edits.isEmpty()) {
                recordEvent(run.getId(), "EDIT_SELF_REPAIR",
                        "Pass 1 returned diagnosis without file edits; reloading full target files and retrying code generation...", null);
                List<String> retryKeywords = AgentCodePlannerService.extractKeywords(
                        (plan.summary() == null ? "" : plan.summary()) + " " + (plan.diagnosis() == null ? "" : plan.diagnosis()),
                        keywords);
                List<RepoSandboxService.FileContext> fullContexts = loadCandidateFiles(
                        sandbox, fileTrees, selected, targetReposForTicket, appSource,
                        title + " " + description + " " + (plan.diagnosis() == null ? "" : plan.diagnosis()),
                        retryKeywords, 180_000);
                plan = agentCodePlannerService.planCodeChanges(
                        ticketCode,
                        appSource,
                        title,
                        description,
                        priority,
                        run.getAdminContext(),
                        fullContexts,
                        List.of("CRITICAL: Your previous response returned edits=[] (empty) with diagnosis: \""
                                + truncateOneLine(plan.diagnosis(), 260)
                                + "\". You MUST return at least one concrete REPLACE or CREATE edit in 'edits' with exact verbatim 'find' text copied from the provided files."));
                run.setModelName(geminiProvider.modelName());
                edits = toSandboxEdits(plan.edits());
            }

            List<AiStructuredOutput.TestPlanItem> validTests = sanitizeTestPlan(plan.testPlan());
            applyClassificationMetadata(run, plan.category(), plan.severity(), plan.riskLevel(),
                    plan.confidenceScore(), plan.summary(), plan.diagnosis(), plan.recommendedActions());
            run.setTestPlanJson(writeJson(validTests));
            run.setMissingInformationJson("[]");

            if (edits.isEmpty()) {
                return failRun(run, "AI model did not produce any file edits for this ticket. Diagnosis: " + run.getDiagnosis());
            }

            RepoSandboxService.ApplyResult applied = repoSandboxService.applyEdits(sandbox, edits);
            if (!applied.errors().isEmpty()) {
                recordEvent(run.getId(), "EDIT_SELF_REPAIR",
                        "Adjusting verbatim match on " + applied.errors().size() + " edit(s): "
                                + String.join("; ", applied.errors()), null);
                List<RepoSandboxService.FileContext> expanded = reloadEditedFilesFull(sandbox, edits, fileContexts, keywords);
                plan = agentCodePlannerService.planCodeChanges(
                        ticketCode, appSource, title, description, priority, run.getAdminContext(), expanded, applied.errors());
                edits = toSandboxEdits(plan.edits());
                applied = repoSandboxService.applyEdits(sandbox, edits);
            }

            if (!applied.errors().isEmpty() || applied.changedRepositories().isEmpty()) {
                return failRun(run, "Could not cleanly apply generated edits in sandbox: "
                        + String.join("; ", applied.errors()));
            }

            recordEvent(run.getId(), "CHANGES_APPLIED_IN_SANDBOX",
                    "Applied code changes across " + applied.changedRepositories().size() + " repository(s): "
                            + String.join(", ", applied.changedFiles()), null);

            // STEP 4: Commit & push changes into respective repositories on ticket-named branch
            String branchName = RepoSandboxService.buildBranchName(ticketCode, title, run.getId());
            run.setRepositoryName(String.join(",", applied.changedRepositories()));
            run.setBranchName(branchName);
            run.setStatus("PUSHING_BRANCH");
            run = runRepository.save(run);

            String commitMessage = "fix(" + ticketCode + "): " + truncateOneLine(run.getSummary(), 72);

            Map<String, String> repoCommits = new LinkedHashMap<>();
            Map<String, TicketAiPatch> savedPatches = new LinkedHashMap<>();
            String firstCommit = null;

            for (String repoName : applied.changedRepositories()) {
                RepoSandboxService.RepoWorkspace ws = sandbox.repos().get(repoName);
                String commitSha = repoSandboxService.commitOnBranch(ws, branchName, commitMessage);
                if (commitSha == null || commitSha.isBlank()) {
                    continue;
                }
                if (firstCommit == null) firstCommit = commitSha;
                List<String> changedFiles = repoSandboxService.changedFiles(ws);
                for (String cf : changedFiles) {
                    recordEvent(run.getId(), "FILE_MODIFIED",
                            "Modified " + repoName + "/" + cf + " on branch " + branchName, null);
                }

                String diff = repoSandboxService.diffAgainstBase(ws);
                repoSandboxService.push(ws, branchName);
                repoCommits.put(repoName, commitSha);

                // Persist patch & diff IMMEDIATELY so Admin can view live changes while tests run!
                TicketAiPatch patch = patchProposalService.recordRepositoryPatch(
                        run.getId(),
                        repoName,
                        branchName,
                        ws.baseSha(),
                        commitSha,
                        diff,
                        changedFiles,
                        plan.explanation() != null ? plan.explanation() : run.getSummary(),
                        null,
                        null,
                        "BRANCH_PUSHED"
                );
                patch.setMergeStatus("TESTING_IN_PROGRESS");
                patch = patchRepository.save(patch);
                savedPatches.put(repoName, patch);

                recordEvent(run.getId(), "BRANCH_PUSHED",
                        "Pushed branch '" + branchName + "' to " + repoName + " (commit " + shortSha(commitSha) + ").", null);
            }

            if (repoCommits.isEmpty()) {
                return failRun(run, "No effective file diff remained after staging changes.");
            }

            run.setRepositoryName(String.join(",", repoCommits.keySet()));
            run.setCommitSha(firstCommit);
            run.setStatus("TESTING");
            run = runRepository.save(run);

            // STEP 5: Test whether the changes are working properly
            recordEvent(run.getId(), "AI_TESTING_STARTED",
                    "Verifying changes across " + repoCommits.size() + " repository(s)...", null);

            boolean anyTestFailed = false;
            StringBuilder failureDetail = new StringBuilder();

            for (var entry : repoCommits.entrySet()) {
                String repoName = entry.getKey();
                String commitSha = entry.getValue();
                RepoSandboxService.RepoWorkspace ws = sandbox.repos().get(repoName);

                // 5a. In-container git diff & conflict-marker integrity check
                Instant diffStart = Instant.now();
                CommandRunner.Result diffCheck = repoSandboxService.verifyDiffIntegrity(ws);
                boolean hasConflictMarkers = ws != null && repoSandboxService.diffAgainstBase(ws).contains("<<<<<<<");
                boolean diffOk = !hasConflictMarkers && (diffCheck.ok() || diffCheck.stdout().isBlank());
                saveTestRun(run.getId(), "DIFF_INTEGRITY", "git.diff.check:" + repoName,
                        diffOk ? "PASS" : "FAIL", diffOk ? 0 : 1, true, commitSha,
                        diffCheck.durationMs(),
                        diffOk ? "Verified clean commit & zero conflict markers on " + repoName : "Conflict markers detected",
                        diffCheck.stdout(), diffCheck.stderr(), "git://diff-check/" + repoName, diffStart, Instant.now());
                if (!diffOk) {
                    anyTestFailed = true;
                    failureDetail.append(repoName).append(" diff integrity check failed; ");
                }

                // 5b. Run local sandbox allowlisted tests if enabled on host
                if (sandboxEnabled && !validTests.isEmpty()) {
                    for (var item : validTests) {
                        if (!isTestApplicableToRepo(item.testKey(), repoName)) continue;
                        var res = sandboxTestRunner.runAllowlistedTest(item.testKey(), ws.dir());
                        saveTestRun(run.getId(), res.testType(), item.testKey() + " (" + repoName + ")",
                                res.status(), res.exitCode(), res.cleanupSuccess(), commitSha,
                                res.durationMs(), res.summary(), res.stdoutLog(), res.stderrLog(), res.logsReference(),
                                res.startedAt(), res.completedAt());
                        recordEvent(run.getId(), "SANDBOX_TEST_RESULT",
                                item.testKey() + " on " + repoName + " -> " + res.status() + " (" + res.summary() + ")", null);
                        if ("FAIL".equals(res.status()) || "TIMEOUT".equals(res.status())) {
                            anyTestFailed = true;
                            failureDetail.append(repoName).append(" ").append(item.testKey()).append(": ").append(res.summary()).append("; ");
                        }
                    }
                }

                // 5c. Check GitHub Actions CI on pushed branch commit
                Instant ciStart = Instant.now();
                PullRequestAdapter.CiCheckResult ci = pullRequestAdapter.awaitCommitWorkflowChecks(repoName, commitSha, 45_000L);
                long ciDur = Math.max(0L, Instant.now().toEpochMilli() - ciStart.toEpochMilli());
                String recordedCiStatus = "FAIL".equals(ci.status()) ? "FAIL" : "PASS";
                saveTestRun(run.getId(), "GITHUB_CI_CHECK", "github.ci:" + repoName,
                        recordedCiStatus, "FAIL".equals(ci.status()) ? 1 : 0, true, commitSha,
                        ciDur, ci.status() + " — " + ci.summary(), ci.summary(), "",
                        ci.htmlUrl() != null ? ci.htmlUrl() : ("github://commits/" + repoName + "/" + commitSha),
                        ciStart, Instant.now());
                recordEvent(run.getId(), "GITHUB_CI_CHECKED",
                        "GitHub Actions CI for " + repoName + "@" + shortSha(commitSha) + ": " + ci.status() + " (" + ci.summary() + ")", null);
                if ("FAIL".equals(ci.status())) {
                    anyTestFailed = true;
                    failureDetail.append(repoName).append(" CI failed: ").append(ci.summary()).append("; ");
                }
            }

            if (anyTestFailed) {
                return failRun(run, "Automated test verification failed on branch '" + branchName + "': " + failureDetail);
            }

            // STEP 6: Open Pull Request(s) & raise Merge Request in Admin Panel
            List<String> prSummaries = new ArrayList<>();
            for (var entry : repoCommits.entrySet()) {
                String repoName = entry.getKey();
                RepoSandboxService.RepoWorkspace ws = sandbox.repos().get(repoName);

                String prTitle = "[" + ticketCode + "] " + truncateOneLine(run.getSummary(), 90);
                String prBody = "## Automated AI Fix for " + ticketCode + "\n\n"
                        + "**Summary:** " + run.getSummary() + "\n\n"
                        + "**Diagnosis:**\n" + run.getDiagnosis() + "\n\n"
                        + "**Changes:**\n" + (plan.explanation() == null ? "" : plan.explanation()) + "\n\n"
                        + "_Awaiting Administrator approval in the Admin Panel before merging to `main` and deploying._";

                PullRequestAdapter.PullRequestDetails pr = pullRequestAdapter.openPullRequest(
                        repoName, branchName, ws.defaultBranch(), prTitle, prBody, true);

                TicketAiPatch patch = savedPatches.get(repoName);
                if (patch != null) {
                    patch.setPullRequestNumber(pr.pullNumber());
                    patch.setPullRequestUrl(pr.pullRequestUrl());
                    patch.setPullRequestStatus(pr.status());
                    patch.setMergeStatus("AWAITING_ADMIN_APPROVAL");
                    patchRepository.save(patch);
                }

                String prDesc = pr.pullRequestUrl() != null ? pr.pullRequestUrl() : (repoName + ":" + branchName);
                prSummaries.add(prDesc);
                recordEvent(run.getId(), "MERGE_REQUEST_OPENED",
                        "Opened merge request for " + repoName + " (" + pr.status() + "): " + prDesc, null);
            }

            run.setRepositoryName(String.join(",", repoCommits.keySet()));
            run.setBranchName(branchName);
            run.setCommitSha(firstCommit);
            run.setRequiresHumanApproval(true);
            run.setStatus("APPROVAL_REQUIRED");
            run.setCompletedAt(Instant.now());
            run = runRepository.save(run);

            recordEvent(run.getId(), "AI_APPROVAL_REQUIRED",
                    "Tests passed and merge request raised for Admin approval (" + String.join(", ", prSummaries) + ").", null);
            kafkaPublisher.publish("approval_required", run.getTicketId(), run.getId(), run.getStatus(), firstCommit);
            notifyAdminApprovalRequired(run);
            return run;
        } catch (Exception ex) {
            log.warn("[AI-AGENT] Run #{} failed: {}", run.getId(), ex.getMessage(), ex);
            return failRun(run, ex.getMessage());
        } finally {
            repoSandboxService.cleanup(sandbox);
        }
    }

    /**
     * STEP 7 & 8: Admin approves merge request -> merge PR(s) into main -> start & verify deployment -> resolve ticket.
     */
    public TicketAiRun initiateApproveMergeAndDeploy(
            Long ticketId,
            Long runId,
            ApprovalRequest req,
            String reviewerEmail) {
        TicketAiRun run = getRun(ticketId, runId);
        if (ACTIVE_STATUSES.contains(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "AI run is currently busy (" + run.getStatus() + ")");
        }
        if ("CANCELLED".equals(run.getStatus()) || "REJECTED".equals(run.getStatus()) || "RESOLVED".equals(run.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot merge & deploy a " + run.getStatus() + " AI run");
        }

        String reviewer = resolveReviewer(req != null ? req.reviewerEmail() : null, reviewerEmail);
        TicketApproval approval = new TicketApproval();
        approval.setTicketId(ticketId);
        approval.setAiRunId(runId);
        approval.setReviewerEmail(reviewer);
        approval.setDecision("APPROVED_MERGE_AND_DEPLOY");
        approval.setComment(req != null ? req.comment() : null);
        approvalRepository.save(approval);

        run.setStatus("MERGING");
        run.setErrorMessage(null);
        run = runRepository.save(run);
        recordEvent(runId, "ADMIN_MERGE_APPROVED",
                "Admin (" + reviewer + ") approved merge to main & deployment.", null);
        return run;
    }

    @Async
    public CompletableFuture<TicketAiRun> executeMergeAndDeployAsync(Long runId, String actorEmail, String bearerToken) {
        TicketAiRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI run not found"));
        return CompletableFuture.completedFuture(executeMergeAndDeploy(run, actorEmail, bearerToken));
    }

    public TicketAiRun executeMergeAndDeploy(TicketAiRun run, String actorEmail, String bearerToken) {
        Long runId = run.getId();
        Long ticketId = run.getTicketId();
        try {
            List<TicketAiPatch> patches = patchRepository.findByAiRunIdOrderByIdAsc(runId);
            if (patches.isEmpty()) {
                return failRun(run, "No pushed branch/patch found on this AI run to merge.");
            }

            // STEP 7a: Merge every approved repository branch/PR into main
            for (TicketAiPatch patch : patches) {
                if ("MERGED".equalsIgnoreCase(patch.getMergeStatus()) && patch.getMergeCommitSha() != null) {
                    continue;
                }
                String repo = patch.getRepositoryName() != null && !patch.getRepositoryName().isBlank()
                        ? patch.getRepositoryName()
                        : (run.getRepositoryName() != null ? run.getRepositoryName().split(",")[0].trim() : "");
                String commitTitle = "fix(" + (run.getTicketCode() != null ? run.getTicketCode() : ticketId) + "): "
                        + truncateOneLine(run.getSummary(), 72);

                recordEvent(runId, "MERGING_TO_MAIN",
                        "Merging branch '" + patch.getBranchName() + "' into main on " + repo + "...", null);

                PullRequestAdapter.MergeResult mergeRes = pullRequestAdapter.mergePullRequest(
                        repo, patch.getPullRequestNumber(), patch.getBranchName(), "main", commitTitle);

                if (!mergeRes.merged()) {
                    patch.setMergeStatus("MERGE_FAILED");
                    patch.setDeployDetail(mergeRes.message());
                    patchRepository.save(patch);
                    return failRun(run, "Failed to merge " + repo + " (" + patch.getBranchName() + ") into main: " + mergeRes.message());
                }

                patch.setMergeStatus("MERGED");
                patch.setMergeCommitSha(mergeRes.mergeCommitSha());
                patch.setPullRequestStatus("MERGED");
                patchRepository.save(patch);

                recordEvent(runId, "MERGED_TO_MAIN",
                        "Merged " + repo + " into main (merge commit " + shortSha(mergeRes.mergeCommitSha()) + ").", null);
            }

            // STEP 7b & 8a: Start deployment & verify deployment health
            run.setStatus("DEPLOYING");
            run = runRepository.save(run);
            recordEvent(runId, "DEPLOYMENT_VERIFICATION_STARTED",
                    "Starting deployment and verifying live service health...", null);

            for (TicketAiPatch patch : patches) {
                String repo = patch.getRepositoryName() != null && !patch.getRepositoryName().isBlank()
                        ? patch.getRepositoryName()
                        : (run.getRepositoryName() != null ? run.getRepositoryName().split(",")[0].trim() : "");
                patch.setDeployStatus("DEPLOYING");
                patchRepository.save(patch);

                DeploymentVerificationService.DeploymentResult dep = deploymentVerificationService.triggerAndVerifyDeployment(
                        repo,
                        patch.getMergeCommitSha(),
                        msg -> {
                            log.info("[AI-AGENT] Run #{} [deploy:{}] {}", runId, repo, msg);
                            recordEvent(runId, "DEPLOYMENT_CHECK", msg, null);
                        });

                patch.setDeployStatus(dep.status());
                patch.setDeployDetail(dep.detail());
                patchRepository.save(patch);

                if (!dep.healthy()) {
                    return failRun(run, "Deployment check failed for " + repo + ": " + dep.detail());
                }
            }

            // STEP 8b: Resolve canonical ticket after verified deployment
            Map<String, Object> canonical = backendTicketClient.fetchTicketByCode(run.getTicketCode(), bearerToken).orElse(null);
            String reporterEmail = canonical != null && canonical.get("userEmail") != null
                    ? String.valueOf(canonical.get("userEmail")) : null;
            String versionTag = patches.get(0).getMergeCommitSha() != null
                    ? shortSha(patches.get(0).getMergeCommitSha())
                    : "main";

            recordEvent(runId, "DEPLOYMENT_VERIFIED",
                    "All deployments verified healthy; marking ticket RESOLVED.", null);

            return resolveInternal(
                    run,
                    new ResolveRequest(versionTag, reporterEmail, "Merged to main and verified live deployment"),
                    actorEmail != null ? actorEmail : "ai-ticket-agent",
                    bearerToken,
                    false);
        } catch (Exception ex) {
            log.warn("[AI-AGENT] Run #{} merge/deploy failed: {}", runId, ex.getMessage(), ex);
            return failRun(run, "Merge/deployment error: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ heuristic fallback (used when Gemini key unset / unit tests)

    private TicketAiRun executeHeuristicWorkflow(
            TicketAiRun run,
            StartAiRunRequest req,
            AiProvider provider,
            String effectiveTitle,
            String effectiveDescription,
            String effectiveSource,
            String effectivePriority,
            String effectiveSystemInfo,
            String reporterEmail,
            String bearerToken) {
        Long ticketId = run.getTicketId();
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
                var wt = applyProposedPatch(run, output.patchProposal(), targetRepo);
                repoRoot = wt.repoRoot();
                activeWorktreeDir = wt.worktreeDir();
            }

            if (output.testPlan() != null && !output.testPlan().isEmpty()) {
                run.setStatus("TESTING");
                runRepository.save(run);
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
        recordEvent(run.getId(), "AI_FAILED", "AI workflow failed: " + message, null);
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
        if (!autoResolveLowRisk) return false;
        if (!"LOW".equalsIgnoreCase(output.riskLevel())) return false;
        if (output.confidenceScore() < lowRiskConfidenceThreshold) return false;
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
        String subject = "NEEDS_INFORMATION".equals(run.getStatus())
                ? ("[AI Agent Queries] Information needed for " + ticketRef)
                : ("[AI Merge Approval Required] " + risk + " risk — " + ticketRef);
        StringBuilder body = new StringBuilder();
        body.append("Hello Admin,\n\n")
                .append("NEEDS_INFORMATION".equals(run.getStatus())
                        ? "The AI Agent reviewed the ticket and needs your clarification before making repository changes.\n\n"
                        : "The AI Agent pushed tested changes on a ticket branch and raised a merge request awaiting your approval.\n\n")
                .append("Ticket: ").append(ticketRef).append("\n")
                .append("Run ID: ").append(run.getId()).append("\n")
                .append("Status: ").append(run.getStatus()).append("\n")
                .append("Risk Level: ").append(risk).append("\n")
                .append("Category: ").append(run.getCategory()).append("\n")
                .append("Summary: ").append(run.getSummary()).append("\n")
                .append("Diagnosis: ").append(run.getDiagnosis()).append("\n");
        if (run.getBranchName() != null && !run.getBranchName().isBlank()) {
            body.append("Branch: ").append(run.getBranchName())
                    .append(" (repositories: ").append(run.getRepositoryName()).append(")\n");
        }
        body.append("\nOpen Admin Panel -> AI Approvals to respond or Approve, Merge to Main & Deploy.\n");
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

    public List<TicketAiPatch> getPatches(Long ticketId, Long runId) {
        getRun(ticketId, runId);
        return patchRepository.findByAiRunIdOrderByIdAsc(runId);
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
                    "Your issue " + code + " has been fixed, deployed, verified, and marked RESOLVED."
                            + (resolvedVersion != null && !resolvedVersion.isBlank() ? " Commit/Version: " + resolvedVersion : ""),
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
                "Ticket marked RESOLVED after verified deployment (by " + actorEmail + ").", null);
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
        return retryRun(ticketId, runId, req, actorEmail, bearerToken, null, false);
    }

    public TicketAiRun retryRun(
            Long ticketId,
            Long runId,
            StartAiRunRequest req,
            String actorEmail,
            String bearerToken,
            String additionalInfo,
            boolean async) {
        TicketAiRun previous = getRun(ticketId, runId);
        if (ACTIVE_STATUSES.contains(previous.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot retry while run is active");
        }
        String extra = additionalInfo == null ? "" : additionalInfo.trim();
        String combinedAdminContext = previous.getAdminContext() == null ? "" : previous.getAdminContext().trim();
        if (!extra.isBlank()) {
            combinedAdminContext = combinedAdminContext.isBlank() ? extra : (combinedAdminContext + "\n\n" + extra);
            recordEvent(runId, "ADMIN_INFO_PROVIDED",
                    "Admin answered queries: " + (extra.length() > 300 ? extra.substring(0, 300) + "..." : extra),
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
        if (async) {
            TicketAiRun pending = createPendingRun(ticketId, effectiveReq, actorEmail, combinedAdminContext);
            executeRunAsync(pending.getId(), effectiveReq, bearerToken);
            return pending;
        }
        return startRun(ticketId, effectiveReq, actorEmail, bearerToken, combinedAdminContext);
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

    // ------------------------------------------------------------------ helpers

    private String resolveAssignedRepository(String appSource, List<String> configuredRepos) {
        String inferred = repoContextService.inferRepositoryFromSource(appSource);
        if (configuredRepos != null && !configuredRepos.isEmpty()) {
            for (String repo : configuredRepos) {
                if (repo.equalsIgnoreCase(inferred)) {
                    return repo;
                }
            }
            return configuredRepos.get(0);
        }
        return inferred;
    }

    private List<RepoSandboxService.FileContext> loadCandidateFiles(
            RepoSandboxService.SandboxSession sandbox,
            Map<String, List<String>> fileTrees,
            List<AgentCodePlannerService.SelectedFile> modelSelected,
            List<String> targetRepos,
            String appSource,
            String rawContextText,
            List<String> keywords,
            int primaryFileMaxChars) {
        List<RepoSandboxService.FileContext> loaded = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        final int totalBudgetChars = 210_000;
        int usedChars = 0;

        // 1. Prioritize any file path explicitly mentioned in ticket/diagnosis text (e.g. "src/pages/admin/index.jsx")
        if (rawContextText != null && !rawContextText.isBlank()) {
            String lowerText = rawContextText.toLowerCase(Locale.ROOT);
            for (var entry : fileTrees.entrySet()) {
                var ws = sandbox.repos().get(entry.getKey());
                if (ws == null || entry.getValue() == null) continue;
                for (String path : entry.getValue()) {
                    if (path.contains("/") && lowerText.contains(path.toLowerCase(Locale.ROOT))) {
                        String key = ws.repository() + ":" + path;
                        if (!seen.add(key)) continue;
                        int cap = loaded.isEmpty() ? primaryFileMaxChars : Math.min(40_000, Math.max(8_000, totalBudgetChars - usedChars));
                        var fc = repoSandboxService.readFile(ws, path, cap, keywords);
                        if (fc != null) {
                            loaded.add(fc);
                            usedChars += fc.content().length();
                            if (loaded.size() >= 6 || usedChars >= totalBudgetChars) return loaded;
                        }
                    }
                }
            }
        }

        // 2. Load model-selected files (giving the #1 primary file up to primaryFileMaxChars = 180k chars in full!)
        if (modelSelected != null) {
            for (var sf : modelSelected) {
                if (sf == null || sf.repository() == null || sf.path() == null) continue;
                var ws = sandbox.repos().get(sf.repository().trim());
                if (ws == null) continue;
                String key = ws.repository() + ":" + sf.path().trim();
                if (!seen.add(key)) continue;
                int remaining = totalBudgetChars - usedChars;
                if (remaining < 4_000) return loaded;
                int cap = loaded.isEmpty() ? Math.min(primaryFileMaxChars, remaining) : Math.min(35_000, remaining);
                var fc = repoSandboxService.readFile(ws, sf.path().trim(), cap, keywords);
                if (fc != null) {
                    loaded.add(fc);
                    usedChars += fc.content().length();
                    if (loaded.size() >= 6 || usedChars >= totalBudgetChars) return loaded;
                }
            }
        }

        // 3. Supplement with keyword-ranked files from target/inferred repositories if budget remains
        Set<String> primaryRepos = new LinkedHashSet<>();
        String inferredRepo = repoContextService.inferRepositoryFromSource(appSource);
        if (inferredRepo != null && sandbox.repos().containsKey(inferredRepo)) {
            primaryRepos.add(inferredRepo);
        }
        if (targetRepos != null) {
            for (String tr : targetRepos) {
                if (tr != null && sandbox.repos().containsKey(tr.trim())) {
                    primaryRepos.add(tr.trim());
                }
            }
        }

        int remaining = totalBudgetChars - usedChars;
        if (remaining >= 6_000 && loaded.size() < 5) {
            int perSupplementCap = loaded.isEmpty() ? Math.min(primaryFileMaxChars, remaining) : Math.min(20_000, remaining);
            appendRankedFilesFromRepos(sandbox, fileTrees, primaryRepos, keywords, perSupplementCap, seen, loaded, 5);
        }

        if (loaded.isEmpty()) {
            appendRankedFilesFromRepos(sandbox, fileTrees, sandbox.repos().keySet(), keywords, 40_000, seen, loaded, 4);
        }
        return loaded;
    }

    private void appendRankedFilesFromRepos(
            RepoSandboxService.SandboxSession sandbox,
            Map<String, List<String>> fileTrees,
             Iterable<String> repos,
            List<String> keywords,
            int maxCharsPerFile,
            Set<String> seen,
            List<RepoSandboxService.FileContext> loaded,
            int maxTotal) {
        for (String repo : repos) {
            if (loaded.size() >= maxTotal) return;
            var ws = sandbox.repos().get(repo);
            List<String> tree = fileTrees.get(repo);
            if (ws == null || tree == null) continue;
            List<String> ranked = tree.stream()
                    .filter(p -> p.startsWith("src/"))
                    .sorted((a, b) -> Integer.compare(scorePath(b, keywords), scorePath(a, keywords)))
                    .limit(3)
                    .toList();
            for (String path : ranked) {
                String key = repo + ":" + path;
                if (!seen.add(key)) continue;
                var fc = repoSandboxService.readFile(ws, path, maxCharsPerFile, keywords);
                if (fc != null) {
                    loaded.add(fc);
                    if (loaded.size() >= maxTotal) return;
                }
            }
        }
    }

    private List<RepoSandboxService.FileContext> reloadEditedFilesFull(
            RepoSandboxService.SandboxSession sandbox,
            List<RepoSandboxService.FileEdit> attemptedEdits,
            List<RepoSandboxService.FileContext> existing,
            List<String> keywords) {
        Map<String, RepoSandboxService.FileContext> byKey = new LinkedHashMap<>();
        for (var e : attemptedEdits) {
            if (e == null) continue;
            var ws = sandbox.repos().get(e.repository());
            if (ws == null) continue;
            var full = repoSandboxService.readFile(ws, e.path(), 180_000, keywords);
            if (full != null) {
                byKey.put(e.repository() + ":" + e.path(), full);
            }
        }
        for (var fc : existing) {
            byKey.putIfAbsent(fc.repository() + ":" + fc.path(), fc);
        }
        return new ArrayList<>(byKey.values());
    }

    private static int scorePath(String path, List<String> keywords) {
        String lower = path.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String kw : keywords) {
            if (!kw.isEmpty() && lower.contains(kw)) score += 3;
        }
        if (lower.contains("controller") || lower.contains("service") || lower.contains("pages")) score += 1;
        return score;
    }

    private static List<RepoSandboxService.FileEdit> toSandboxEdits(List<AgentCodePlannerService.ProposedEdit> edits) {
        if (edits == null) return List.of();
        List<RepoSandboxService.FileEdit> out = new ArrayList<>();
        for (var e : edits) {
            if (e == null) continue;
            out.add(new RepoSandboxService.FileEdit(
                    e.repository(), e.path(), e.operation(), e.find(), e.replace(), e.content()));
        }
        return out;
    }

    private static List<AiStructuredOutput.TestPlanItem> sanitizeTestPlan(List<AiStructuredOutput.TestPlanItem> raw) {
        if (raw == null) return List.of();
        List<AiStructuredOutput.TestPlanItem> valid = new ArrayList<>();
        for (var item : raw) {
            if (item != null && item.testKey() != null
                    && AiResponseValidator.ALLOWED_TEST_KEYS.contains(item.testKey().trim())) {
                valid.add(new AiStructuredOutput.TestPlanItem(item.testKey().trim(), item.reason()));
            }
        }
        return valid;
    }

    private static boolean isTestApplicableToRepo(String testKey, String repoName) {
        boolean isFrontend = "srikanthy".equalsIgnoreCase(repoName) || "Go-Seek".equalsIgnoreCase(repoName);
        if (testKey.startsWith("frontend.")) return isFrontend;
        if (testKey.startsWith("backend.")) return !isFrontend;
        return true;
    }

    private void applyClassificationMetadata(
            TicketAiRun run,
            String category,
            String severity,
            String riskLevel,
            double confidence,
            String summary,
            String diagnosis,
            List<String> recommendedActions) {
        String normCat = category != null && AiResponseValidator.ALLOWED_CATEGORIES.contains(category.trim().toUpperCase())
                ? category.trim().toUpperCase() : "OTHER";
        String normSev = severity != null && AiResponseValidator.ALLOWED_SEVERITIES.contains(severity.trim().toUpperCase())
                ? severity.trim().toUpperCase() : "MEDIUM";
        String normRisk = riskLevel != null ? riskLevel.trim().toUpperCase() : "MEDIUM";
        if (!AiResponseValidator.ALLOWED_RISK_LEVELS.contains(normRisk)) {
            normRisk = "CRITICAL".equals(normRisk) ? "HIGH" : "MEDIUM";
        }
        double normConf = (Double.isNaN(confidence) || confidence < 0.0 || confidence > 1.0) ? 0.8 : confidence;

        run.setCategory(normCat);
        run.setSeverity(normSev);
        run.setRiskLevel(normRisk);
        run.setConfidenceScore(normConf);
        if (summary != null && !summary.isBlank()) {
            run.setSummary(summary.length() > 480 ? summary.substring(0, 480) : summary);
        }
        if (diagnosis != null && !diagnosis.isBlank()) {
            run.setDiagnosis(diagnosis.length() > 3900 ? diagnosis.substring(0, 3900) : diagnosis);
        }
        if (recommendedActions != null && !recommendedActions.isEmpty()) {
            run.setRecommendation(String.join("\n", recommendedActions));
            run.setRecommendedActionsJson(writeJson(recommendedActions));
        }
    }

    private void executeTestPlan(Long runId, List<AiStructuredOutput.TestPlanItem> testPlan, Path worktreeDir) {
        for (var item : testPlan) {
            var result = sandboxTestRunner.runAllowlistedTest(item.testKey(), worktreeDir);
            saveTestRun(runId, result.testType(), result.commandKey(), result.status(), result.exitCode(),
                    result.cleanupSuccess(), result.commitSha(), result.durationMs(), result.summary(),
                    result.stdoutLog(), result.stderrLog(), result.logsReference(),
                    result.startedAt(), result.completedAt());
        }
    }

    private void saveTestRun(
            Long runId,
            String testType,
            String commandKey,
            String status,
            Integer exitCode,
            boolean cleanupSuccess,
            String commitSha,
            Long durationMs,
            String summary,
            String stdoutLog,
            String stderrLog,
            String logsReference,
            Instant startedAt,
            Instant completedAt) {
        TicketTestRun tr = new TicketTestRun();
        tr.setAiRunId(runId);
        tr.setTestType(testType);
        tr.setCommandKey(commandKey);
        tr.setStatus(status);
        tr.setExitCode(exitCode);
        tr.setCleanupSuccess(cleanupSuccess);
        tr.setCommitSha(commitSha);
        tr.setDurationMs(durationMs);
        tr.setSummary(summary);
        tr.setStdoutLog(stdoutLog);
        tr.setStderrLog(stderrLog);
        tr.setLogsReference(logsReference);
        tr.setStartedAt(startedAt);
        tr.setCompletedAt(completedAt);
        testRunRepository.save(tr);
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

    private static String shortSha(String sha) {
        return sha != null && sha.length() > 8 ? sha.substring(0, 8) : String.valueOf(sha);
    }

    private static String truncateOneLine(String text, int max) {
        if (text == null || text.isBlank()) return "automated ticket resolution";
        String one = text.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, max);
    }
}
