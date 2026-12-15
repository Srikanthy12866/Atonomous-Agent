# ai-ticket-agent

Standalone AI-assisted ticket triage, diagnosis, code-generation, and verification microservice for the Go-Seek ecosystem. The service runs on port `8084` by default and stores AI execution data separately from the main ticket database.

## Current Status

This project currently provides AI-assisted triage and diagnosis. It is not yet a complete autonomous code-resolution system.

### Currently available

- Deterministic heuristic ticket classification
- Optional Google Gemini structured diagnosis & patch-proposal provider
- AI run persistence and audit events
- AI diagnosis, recommendation, confidence, risk, and test-plan storage
- PII and secret redaction before model calls
- Prompt-injection pattern detection
- Strict AI response validation
- Allowlisted read-only tool registry
- Human approval, rejection, retry, cancellation, and feedback endpoints
- Idempotency protection for duplicate AI runs
- Disabled-by-default sandbox test-runner interface

### Not yet implemented

- Real ticket retrieval from `go-seek-backend`
- Kafka-based AI run consumption and progress publishing
- Search of actual ticket history and documentation
- Source-code generation
- Structured patch or diff generation
- Git branch creation
- Pull request creation
- Real test execution
- Ephemeral container or workspace execution
- Test log and artifact storage
- Automatic update of the original ticket to `RESOLVED` or `CLOSED`
- Reporter notification after an approved AI resolution
- Frontend integration with the AI run endpoints
- Production-grade service authentication

The current sandbox implementation records `SKIPPED_SANDBOX_DISABLED` or `SKIPPED_RUNNER_NOT_CONFIGURED`; it does not execute code or tests.

## Technology Requirements

- Java 17 or newer
- Maven 3.9 or newer
- Spring Boot 3.3.4
- Spring Web
- Spring Data JPA
- Spring Validation
- H2 for local development
- MySQL-compatible database for persistent deployments
- Docker or Podman for isolated test execution
- Git for branch and patch workflows
- Network access to the configured AI provider when using an external model

The Maven configuration is defined in [`pom.xml`](pom.xml).

## System Requirements

### Ticket integration

The service must connect to `go-seek-backend` using authenticated service-to-service communication.

Required capabilities:

- Retrieve the canonical ticket by ID or ticket code
- Validate that the ticket exists before starting an AI run
- Read approved ticket diagnostics
- Read ticket source, priority, status, and history
- Update the original ticket only after approval and verification
- Preserve existing ticket ownership and administrator authorization
- Notify the reporter through `email-service` after approved resolution

### AI orchestration

The orchestrator must:

1. Receive a ticket-created event or an administrator request.
2. Create an idempotent AI run.
3. Sanitize ticket data, diagnostics, logs, and retrieved documents.
4. Classify the ticket and determine its risk level.
5. Retrieve similar tickets, documentation, runbooks, and service health data.
6. Generate a structured diagnosis and resolution proposal.
7. Generate a structured test plan using allowlisted test keys.
8. Request additional information when evidence is insufficient.
9. Generate a code patch only when the ticket is eligible for code changes.
10. Run the patch and tests in an isolated environment.
11. Store the result, logs, artifacts, commit SHA, and evidence.
12. Request human approval for medium- and high-risk resolutions.
13. Update the original ticket only after the required approval and verification checks pass.

### Code-generation requirements

Code generation must:

- Generate a structured patch or unified diff
- Never write directly to the production branch
- Create an isolated Git branch or disposable workspace
- Include a short explanation of every changed file
- Generate or update regression tests where appropriate
- Preserve unrelated user changes
- Reject patches outside the approved repository scope
- Require review before merge
- Store the patch checksum and commit SHA
- Attach the pull request or diff reference to the AI run

### Test-execution requirements

Tests must run through fixed, server-side command mappings. The model must never provide arbitrary shell commands for execution.

Initial allowlisted test keys:

| Test key | Intended command or validation |
|---|---|
| `backend.unit` | Focused Maven unit and service tests for `go-seek-backend` |
| `backend.security` | Authentication, authorization, rate-limit, and security tests |
| `frontend.unit` | Focused React tests for `Go-Seek` or `srikanthy` |
| `frontend.build` | Production build for the selected frontend project |
| `diagnostics.readonly` | Read-only service and hardware diagnostic checks |

Each test run must record:

- Test key
- Repository and branch
- Commit SHA
- Start and completion time
- Exit status
- Duration
- Short summary
- Standard output and error references
- Cleanup status

### Sandbox requirements

The real sandbox runner must provide:

- Disposable container or workspace
- No production credentials
- Restricted network access
- CPU, memory, disk, and time limits
- Fixed working-directory boundaries
- Allowlisted commands only
- Guaranteed cleanup on success, failure, timeout, or cancellation
- No direct deployment capability
- Audit events for every executed test

## AI Provider Architecture

The `AiProvider` interface keeps the implementation provider-independent.

### Heuristic provider

`HeuristicAiProvider` is the default local provider. It uses deterministic keyword rules for triage and does not generate source-code changes.

### External provider

`GeminiAiProvider` is enabled when `AI_PROVIDER=gemini` and `AI_API_KEY` is configured. It calls Google's `generateContent` endpoint with `x-goog-api-key` and must return the validated structured response contract. Provider failures must leave the AI run in a failed state and must not change the source ticket.

### Future provider capabilities

- Structured patch generation
- Tool calls through the server-side allowlist
- Retrieval-augmented diagnosis
- Test-result interpretation
- Regression-test generation
- Pull-request description generation

## Safety Requirements

- Never expose API keys, passwords, JWTs, cookies, private keys, or production credentials to the model.
- Treat ticket descriptions, diagnostics, logs, and retrieved documents as untrusted data.
- Detect and isolate prompt-injection attempts.
- Validate every model response against a strict schema.
- Use server-side tool and test allowlists.
- Require human approval for medium- and high-risk changes.
- Require human approval for authentication, authorization, data deletion, database migration, security, and production configuration changes.
- Use real service authentication instead of trusting a caller-controlled `X-Admin-Role` header alone.
- Replace the development default for `INTERNAL_SERVICE_KEY` before deployment.
- Add complete AI action and approval audit trails.
- Support cancellation and emergency disabling of AI execution.
- Do not expose raw diagnostics or personal information through public ticket tracking.

## Data Model

AI execution data is stored independently of the main `Ticket` schema.

- `ticket_ai_runs`
- `ticket_ai_events`
- `ticket_test_runs`
- `ticket_ai_artifacts`
- `ticket_approvals`

Required AI run information:

- Ticket ID and ticket code
- Run status and run type
- Provider, model, and prompt version
- Category, severity, diagnosis, and recommendation
- Missing information
- Test plan and test results
- Confidence and risk level
- Approval requirement and decision
- Patch, branch, pull request, or commit reference
- Error details
- Timestamps and requesting administrator

Use database migrations for persistent environments. `ddl-auto=update` is acceptable only for local development.

## AI Run Lifecycle

```text
PENDING
  -> ANALYZING
  -> NEEDS_INFORMATION
  -> PROPOSED
  -> TESTING
  -> APPROVAL_REQUIRED
  -> APPROVED
  -> VERIFIED
  -> RESOLVED
```

Failure and control states:

```text
FAILED
CANCELLED
REJECTED
REOPENED
```

Keep the existing public ticket statuses compatible with current clients. Use an internal AI state or a versioned transition layer rather than silently changing the public ticket contract.

## API Endpoints

All `/api/tickets/**` endpoints currently require `X-Internal-Service-Key` and `X-Admin-Role: ADMIN`. This is suitable for local development only until stronger service authentication is added.

- `GET /api/health` - Public service health and AI-enabled status
- `POST /api/tickets/{ticketId}/ai/runs` - Start AI triage and diagnosis
- `GET /api/tickets/{ticketId}/ai/runs` - List AI runs
- `GET /api/tickets/{ticketId}/ai/runs/{runId}` - Get AI run details
- `GET /api/tickets/{ticketId}/ai/runs/{runId}/events` - Get audit events
- `GET /api/tickets/{ticketId}/ai/runs/{runId}/artifacts` - Get evidence artifacts
- `GET /api/tickets/{ticketId}/ai/runs/{runId}/tests` - Get test-run records
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/approve` - Approve a proposal
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/reject` - Reject a proposal
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/retry` - Retry a completed or failed run
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/cancel` - Cancel an active run
- `POST /api/tickets/{ticketId}/ai/feedback` - Record reviewer feedback

Additional endpoints required for the complete system:

- `GET /api/tickets/{ticketId}/ai/runs/{runId}/diff` - Retrieve the generated patch or diff
- `GET /api/tickets/{ticketId}/ai/runs/{runId}/pull-request` - Retrieve pull-request metadata
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/verify` - Start or repeat verification
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/resolve` - Resolve after approval and verification
- `POST /api/tickets/{ticketId}/ai/runs/{runId}/reopen` - Reopen a failed or reported resolution

## Event Topics

Use the existing Kafka event pattern where practical:

- `ticket.created`
- `ticket.ai.requested`
- `ticket.ai.started`
- `ticket.ai.progress`
- `ticket.ai.diagnosed`
- `ticket.ai.code_generated`
- `ticket.ai.testing`
- `ticket.ai.approval_required`
- `ticket.ai.approved`
- `ticket.ai.rejected`
- `ticket.ai.completed`
- `ticket.ai.failed`
- `ticket.ai.reopened`

Events should contain IDs, status, references, and checksums. Do not publish secrets or unnecessary personal data.

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `AI_AGENT_PORT` | `8084` | HTTP port |
| `AI_ENABLED` | `true` | Global kill switch for AI run creation |
| `AI_PROVIDER` | `heuristic` | `heuristic` or `gemini` |
| `AI_MODEL` | `gemini-2.5-flash` | Gemini model identifier (`gemini-2.5-flash`, `gemini-2.5-pro`) |
| `AI_PROMPT_VERSION` | `v1` | Prompt contract version |
| `AI_API_KEY` | empty | Google AI Studio / Gemini API key; never commit |
| `AI_BASE_URL` | `https://generativelanguage.googleapis.com/v1beta` | Google Gemini API base URL |
| `AI_TIMEOUT_MS` | `15000` | External provider request timeout |
| `AI_SANDBOX_ENABLED` | `false` | Enables the real sandbox only after implementation and review |
| `AI_SANDBOX_TIMEOUT_MS` | `30000` | Maximum test-run duration |
| `AI_DB_URL` | H2 in-memory | Persistent database URL |
| `AI_DB_USERNAME` | `sa` | Database username |
| `AI_DB_PASSWORD` | empty | Database password |
| `DDL_AUTO` | `update` | Local development schema mode only |
| `BACKEND_URL` | Go-Seek backend URL | Canonical ticket and service context endpoint |
| `AUTH_SERVICE_URL` | Auth service URL | Authentication and authorization integration |
| `EMAIL_SERVICE_URL` | Email service URL | Reporter and administrator notifications |
| `INTERNAL_SERVICE_KEY` | development value | Replace before deployment and do not commit secrets |

## Rollout Requirements

### Phase 1: Read-only triage

- Summary and categorization
- Priority and risk suggestions
- Duplicate detection
- Missing-information detection
- Similar-ticket retrieval
- No code execution
- No automatic ticket resolution

### Phase 2: Diagnosis

- Root-cause suggestions
- Runbook retrieval
- Read-only service health checks
- Human review of recommendations

### Phase 3: Verification

- Generate regression-test suggestions
- Execute fixed allowlisted tests in a sandbox
- Store test logs and evidence
- Record commit or build version

### Phase 4: Code agent

- Generate patch in an isolated branch
- Generate or update regression tests
- Run CI checks
- Open a pull request
- Require human approval before merge

### Phase 5: Limited auto-resolution

- Enable only for low-risk ticket categories
- Require high confidence and passing verification
- Notify the reporter
- Reopen automatically when the issue is reported again

## Testing Requirements

Add and maintain tests for:

- AI response schema validation
- PII and secret redaction
- Prompt-injection detection
- Tool allowlist enforcement
- Test-command allowlist enforcement
- Unauthorized AI endpoint access
- Duplicate active-run prevention
- Idempotency behavior
- Cancellation and timeout handling
- Retry behavior
- Approval and rejection transitions
- Patch scope validation
- Sandbox cleanup
- Failed test reporting
- Source-ticket update behavior
- Reporter notification behavior
- Kafka event publishing and retries

Create an evaluation dataset from historical tickets with human-verified outcomes. Measure diagnosis accuracy and false-resolution rate before enabling automation.

## Success Metrics

- Time to first useful response
- AI diagnosis acceptance rate
- Test pass rate
- Human override rate
- False-resolution rate
- Ticket reopen rate
- Average resolution time
- Duplicate detection accuracy
- Cost per AI run
- Percentage of tickets safely automated

## Local Development

Verify the required tools first:

```bash
java -version
mvn -version
docker --version
git --version
```

Run the current test suite:

```bash
mvn test
```

Run the service:

```bash
mvn spring-boot:run
```

The current project does not include `mvnw` or `mvnw.cmd`, so Maven must be installed separately or added through a future wrapper commit.

The current sandbox implementation is intentionally disabled. Do not set `AI_SANDBOX_ENABLED=true` until the real isolated runner has been implemented, reviewed, and tested.

## Definition of Done

The system is ready for controlled production use only when:

- AI runs retrieve canonical ticket data from the backend.
- AI responses are schema-validated and sanitized.
- Code changes are generated only inside an isolated branch or workspace.
- Tests execute through fixed allowlisted commands.
- Tests run in a disposable sandbox with limits and cleanup.
- Logs, diffs, artifacts, and commit SHAs are persisted.
- High-risk changes require human approval.
- Approved verified results update the original ticket safely.
- Reporter notifications are delivered through `email-service`.
- Admin frontend controls are integrated.
- Service-to-service authentication is cryptographically trustworthy.
- Database migrations are defined for persistent environments.
- Backend, frontend, security, integration, and sandbox tests pass.
- Monitoring, audit logs, failure handling, and emergency shutdown are operational.

---

## Operational Runbook

### Emergency Disablement (Kill Switch)
Set `AI_ENABLED=false` and restart `ai-ticket-agent` to immediately reject new AI runs (`503 Service Unavailable`) while preserving read-only inspection of existing runs and audit logs.

### Enabling Isolated Sandbox Execution
1. Ensure Docker or Podman is installed on the host.
2. Set `AI_SANDBOX_ENABLED=true`, `AI_SANDBOX_MODE=docker`, and `AI_SANDBOX_WORKSPACE_ROOT=<repo-path>`.
3. Verify `GET /api/tickets/{ticketId}/ai/runs/{runId}/tests/{testRunId}/logs` reports `cleanupSuccess: true` and `exitCode: 0` before allowing `VERIFIED` transitions.

### Administrator Approval Workflow
1. Inspect `diagnosis`, `riskLevel`, `confidenceScore`, `events`, and `artifacts` for the run.
2. For `MEDIUM` or `HIGH` risk tickets, review `/diff` and `/tests` logs first.
3. Call `POST /api/tickets/{ticketId}/ai/runs/{runId}/approve` (or `/reject`).
4. Call `POST /api/tickets/{ticketId}/ai/runs/{runId}/verify` to confirm all tests report `PASS`.
5. Call `POST /api/tickets/{ticketId}/ai/runs/{runId}/resolve` to update the canonical ticket in `go-seek-backend` and notify the reporter via `email-service`.

## Troubleshooting Guide

| Symptom | Likely Cause | Resolution |
|---|---|---|
| `401 Unauthorized` on `/api/tickets/**` | Missing/expired Bearer JWT or mismatched `INTERNAL_SERVICE_KEY` | Re-authenticate with `auth-service` or verify `JWT_SECRET` / `INTERNAL_SERVICE_KEY` alignment |
| `403 Forbidden` on `/api/tickets/**` | Caller JWT lacks `ROLE_ADMIN` or `asset:tickets:admin` | Sign in with an administrator account |
| `409 Conflict` on `POST .../runs` | Active run (`PENDING`, `ANALYZING`, `TESTING`) already exists | Poll existing run or call `POST .../cancel` |
| `409 Conflict` on `POST .../resolve` | Run not `APPROVED`/`VERIFIED`, or a test run has `FAIL`/`TIMEOUT`/`CANCELLED` | Re-run verification or fix failing checks |
| Tests remain `SKIPPED` | `AI_SANDBOX_ENABLED=false` (safe default) | Enable sandbox with Docker/Podman when ready |
| `PR creation deferred / LOCAL_PATCH_ONLY` | `GITHUB_TOKEN` is unset | Apply or review the local patch artifact checksum |
