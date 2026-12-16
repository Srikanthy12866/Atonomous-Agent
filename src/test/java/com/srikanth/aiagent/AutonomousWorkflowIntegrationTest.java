package com.srikanth.aiagent;

import com.srikanth.aiagent.client.BackendTicketClient;
import com.srikanth.aiagent.client.EmailNotificationClient;
import com.srikanth.aiagent.dto.AiAgentDtos.*;
import com.srikanth.aiagent.dto.AiStructuredOutput;
import com.srikanth.aiagent.entity.TicketAiPatch;
import com.srikanth.aiagent.entity.TicketAiRun;
import com.srikanth.aiagent.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "app.ai.provider=gemini",
        "app.ai.sandbox.enabled=false"
})
class AutonomousWorkflowIntegrationTest {

    @Autowired private com.srikanth.aiagent.repository.TicketAiRunRepository runRepository;
    @Autowired private com.srikanth.aiagent.repository.TicketAiEventRepository eventRepository;
    @Autowired private com.srikanth.aiagent.repository.TicketTestRunRepository testRunRepository;
    @Autowired private com.srikanth.aiagent.repository.TicketAiArtifactRepository artifactRepository;
    @Autowired private com.srikanth.aiagent.repository.TicketApprovalRepository approvalRepository;
    @Autowired private com.srikanth.aiagent.repository.TicketAiPatchRepository patchRepository;
    @Autowired private AiSanitizer sanitizer;
    @Autowired private AiResponseValidator validator;
    @Autowired private AiToolRegistry toolRegistry;
    @Autowired private HeuristicAiProvider heuristicProvider;
    @Autowired private GeminiAiProvider geminiProvider;
    @Autowired private CommandRunner commandRunner;
    @Autowired private SandboxTestRunner sandboxTestRunner;
    @Autowired private PatchProposalService patchProposalService;
    @Autowired private RepoContextService repoContextService;
    @Autowired private GitWorkspaceService gitWorkspaceService;
    @Autowired private AiKafkaEventPublisher kafkaPublisher;
    @Autowired private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @MockBean private AgentCodePlannerService plannerMock;
    @MockBean private PullRequestAdapter prAdapterMock;
    @MockBean private DeploymentVerificationService deployServiceMock;
    @MockBean private BackendTicketClient backendTicketClient;
    @MockBean private EmailNotificationClient emailNotificationClient;

    private Path tempGitServer;

    @BeforeEach
    void setUpGitOrigin() throws Exception {
        tempGitServer = Files.createTempDirectory("fake-github-");
        Path ownerBareRepo = tempGitServer.resolve("Srikanthy12866").resolve("srikanthy.git");
        Files.createDirectories(ownerBareRepo);
        assertTrue(commandRunner.run(ownerBareRepo, List.of("git", "init", "--bare", "--initial-branch=main"), 15_000, Map.of()).ok());

        Path seed = tempGitServer.resolve("seed-work");
        Files.createDirectories(seed.resolve("src/pages"));
        Files.writeString(seed.resolve("src/pages/Banner.jsx"),
                "export function Banner() {\n  return <div>Old Title</div>;\n}\n");
        assertTrue(commandRunner.run(seed, List.of("git", "init", "--initial-branch=main"), 15_000, Map.of()).ok());
        assertTrue(commandRunner.run(seed, List.of("git", "add", "-A"), 15_000, Map.of()).ok());
        assertTrue(commandRunner.run(seed, List.of(
                "git", "-c", "user.name=Test", "-c", "user.email=test@local", "commit", "-m", "init"), 15_000, Map.of()).ok());
        assertTrue(commandRunner.run(seed, List.of("git", "remote", "add", "origin", ownerBareRepo.toUri().toString()), 15_000, Map.of()).ok());
        assertTrue(commandRunner.run(seed, List.of("git", "push", "-u", "origin", "main"), 15_000, Map.of()).ok());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (tempGitServer != null && Files.exists(tempGitServer)) {
            try (var walk = Files.walk(tempGitServer)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }
    }

    @Test
    void executesFullEightStepFlow_BatchQueries_Clone_Edit_PushBranch_Test_PR_ApproveMerge_VerifyDeploy_Resolve() {
        RepoSandboxService localSandboxService = new RepoSandboxService(
                commandRunner,
                patchProposalService,
                "", // file:// bare repo needs no token header
                "Srikanthy12866",
                tempGitServer.toUri().toString(),
                "srikanthy",
                "",
                30_000L
        );

        TicketAiOrchestratorService orchestrator = new TicketAiOrchestratorService(
                runRepository, eventRepository, testRunRepository, artifactRepository, approvalRepository, patchRepository,
                sanitizer, validator, toolRegistry, heuristicProvider, geminiProvider,
                plannerMock, localSandboxService, sandboxTestRunner, patchProposalService, repoContextService,
                gitWorkspaceService, prAdapterMock, deployServiceMock, backendTicketClient, emailNotificationClient,
                kafkaPublisher, objectMapper,
                true, false, false, false, 0.90, "gemini", "v1", "srikanthy12866@gmail.com"
        );

        when(plannerMock.isLlmReady()).thenReturn(true);
        when(prAdapterMock.isGitHubConfigured()).thenReturn(true);
        when(backendTicketClient.fetchTicketByCode(eq("TCK-9001"), any()))
                .thenReturn(Optional.of(Map.of(
                        "ticketCode", "TCK-9001",
                        "title", "Update banner heading text",
                        "description", "Banner heading should show the new portal title",
                        "appSource", "Srikanthy-Portfolio",
                        "priority", "MEDIUM",
                        "userEmail", "reporter@example.com"
                )));
        when(backendTicketClient.updateTicketStatus(eq(9001L), eq("RESOLVED"), any(), any())).thenReturn(true);
        when(emailNotificationClient.sendNotification(anyString(), anyString(), anyString(), anyString())).thenReturn(true);

        // STEP 1 & 2: First run asks ALL clarifying questions together before cloning
        when(plannerMock.checkClarifications(eq("TCK-9001"), any(), any(), any(), any(), any(), isNull(), anyList()))
                .thenReturn(new AgentCodePlannerService.ClarificationCheck(
                        true,
                        List.of("1. What exact new title text should Banner display?", "2. Should this apply to all themes?"),
                        "FRONTEND_UI", "MEDIUM", "MEDIUM", 0.85,
                        "Clarify banner heading text", "Exact target heading text is unspecified.",
                        List.of("srikanthy"), List.of("banner")
                ));

        StartAiRunRequest startReq = new StartAiRunRequest(
                "TCK-9001", "Srikanthy-Portfolio", "Update banner heading text",
                "Banner heading should show the new portal title", "MEDIUM", null,
                "idem-9001-1", "srikanthy12866@gmail.com", null, null, null);

        TicketAiRun step1Run = orchestrator.startRun(9001L, startReq, "srikanthy12866@gmail.com", null);
        assertEquals("NEEDS_INFORMATION", step1Run.getStatus());
        assertTrue(step1Run.getMissingInformationJson().contains("What exact new title text"));

        // STEP 3-6: Admin answers all queries -> Agent clones repo, edits file, pushes ticket branch, tests, opens PR
        when(plannerMock.checkClarifications(eq("TCK-9001"), any(), any(), any(), any(), any(), argThat(s -> s != null && !s.isBlank()), anyList()))
                .thenReturn(new AgentCodePlannerService.ClarificationCheck(
                        false, List.of(), "FRONTEND_UI", "MEDIUM", "MEDIUM", 0.94,
                        "Update Banner heading to Srikanth Portal", "Updating Banner.jsx heading text.",
                        List.of("srikanthy"), List.of("banner")
                ));
        when(plannerMock.selectFiles(eq("TCK-9001"), any(), any(), any(), any(), anyMap()))
                .thenReturn(List.of(new AgentCodePlannerService.SelectedFile("srikanthy", "src/pages/Banner.jsx")));
        // First pass returns empty edits=[] (reproducing TCK-717591 failure), second pass self-repairs with concrete REPLACE edit!
        when(plannerMock.planCodeChanges(eq("TCK-9001"), any(), any(), any(), any(), any(), anyList(), eq(List.of())))
                .thenReturn(new AgentCodePlannerService.CodeChangePlan(
                        false, List.of(), "FRONTEND_UI", "MEDIUM", "MEDIUM", 0.90,
                        "Update Banner heading to Srikanth Portal",
                        "In src/pages/Banner.jsx, 'Old Title' needs to be updated.",
                        null, List.of(), List.of(), List.of()
                ));
        when(plannerMock.planCodeChanges(eq("TCK-9001"), any(), any(), any(), any(), any(), anyList(), argThat(errs -> errs != null && !errs.isEmpty())))
                .thenReturn(new AgentCodePlannerService.CodeChangePlan(
                        false, List.of(), "FRONTEND_UI", "MEDIUM", "MEDIUM", 0.95,
                        "Update Banner heading to Srikanth Portal",
                        "Replaced 'Old Title' with 'Srikanth Portal' in Banner.jsx.",
                        "Updated src/pages/Banner.jsx per admin specification.",
                        List.of("Merge PR to main"),
                        List.of(new AiStructuredOutput.TestPlanItem("frontend.build", "Verify Vite bundle")),
                        List.of(new AgentCodePlannerService.ProposedEdit(
                                "srikanthy",
                                "src/pages/Banner.jsx",
                                "REPLACE",
                                "  return <div>Old Title</div>;",
                                "  return <div>Srikanth Portal</div>;",
                                null
                        ))
                ));
        when(prAdapterMock.awaitCommitWorkflowChecks(eq("srikanthy"), anyString(), anyLong()))
                .thenReturn(new PullRequestAdapter.CiCheckResult("PASS", "Portfolio Website CI=success", "https://github.com/Srikanthy12866/srikanthy/actions/runs/1"));
        when(prAdapterMock.openPullRequest(eq("srikanthy"), anyString(), eq("main"), anyString(), anyString(), eq(true)))
                .thenReturn(new PullRequestAdapter.PullRequestDetails(
                        true, 42, "https://github.com/Srikanthy12866/srikanthy/pull/42", "OPEN", "PR #42 created"));

        TicketAiRun codedRun = orchestrator.retryRun(
                9001L, step1Run.getId(), null, "srikanthy12866@gmail.com", null,
                "1. Use 'Srikanth Portal'. 2. Yes, all themes.", false);

        assertEquals("APPROVAL_REQUIRED", codedRun.getStatus());
        assertNotNull(codedRun.getBranchName());
        assertTrue(codedRun.getBranchName().startsWith("ai/TCK-9001-"));
        assertEquals("srikanthy", codedRun.getRepositoryName());

        // Verify ticket branch was genuinely pushed to the bare git origin!
        Path bareOrigin = tempGitServer.resolve("Srikanthy12866").resolve("srikanthy.git");
        var branchesOut = commandRunner.run(bareOrigin, List.of("git", "branch", "--list"), 10_000, Map.of());
        assertTrue(branchesOut.stdout().contains(codedRun.getBranchName()), "Expected pushed branch in origin: " + branchesOut.stdout());

        List<TicketAiPatch> patches = orchestrator.getPatches(9001L, codedRun.getId());
        assertEquals(1, patches.size());
        assertEquals(42, patches.get(0).getPullRequestNumber());
        assertTrue(patches.get(0).getDiffContent().contains("+  return <div>Srikanth Portal</div>;"));

        // STEP 7 & 8: Admin approves merge request -> Merge to main -> Verify Deployment -> Mark Ticket RESOLVED
        when(prAdapterMock.mergePullRequest(eq("srikanthy"), eq(42), eq(codedRun.getBranchName()), eq("main"), anyString()))
                .thenReturn(new PullRequestAdapter.MergeResult(true, "merged999sha1234", "MERGED", "Squash-merged PR #42"));
        when(deployServiceMock.triggerAndVerifyDeployment(eq("srikanthy"), eq("merged999sha1234"), any()))
                .thenReturn(new DeploymentVerificationService.DeploymentResult(
                        true, "DEPLOYED_VERIFIED", "Live deployment verified at https://srikanthy12866.github.io/srikanthy/ (HTTP 200)"));

        TicketAiRun merging = orchestrator.initiateApproveMergeAndDeploy(
                9001L, codedRun.getId(), new ApprovalRequest("srikanthy12866@gmail.com", "LGTM, ship it!"), "srikanthy12866@gmail.com");
        assertEquals("MERGING", merging.getStatus());

        TicketAiRun resolved = orchestrator.executeMergeAndDeploy(merging, "srikanthy12866@gmail.com", null);
        assertEquals("RESOLVED", resolved.getStatus());
        assertNotNull(resolved.getResolvedAt());

        TicketAiPatch updatedPatch = orchestrator.getPatches(9001L, codedRun.getId()).get(0);
        assertEquals("MERGED", updatedPatch.getMergeStatus());
        assertEquals("DEPLOYED_VERIFIED", updatedPatch.getDeployStatus());
        verify(backendTicketClient, times(1)).updateTicketStatus(eq(9001L), eq("RESOLVED"), eq("merged99"), any());
        verify(emailNotificationClient, atLeastOnce()).sendNotification(eq("reporter@example.com"), contains("TCK-9001"), anyString(), eq("TCK-9001"));
    }
}
