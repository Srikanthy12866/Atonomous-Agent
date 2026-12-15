CREATE TABLE IF NOT EXISTS ticket_ai_runs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NOT NULL,
    ticket_code VARCHAR(40),
    status VARCHAR(40) NOT NULL,
    run_type VARCHAR(40) NOT NULL,
    model_name VARCHAR(100),
    model_version VARCHAR(60),
    prompt_version VARCHAR(40),
    category VARCHAR(60),
    severity VARCHAR(30),
    summary TEXT,
    diagnosis TEXT,
    recommendation TEXT,
    missing_information_json TEXT,
    recommended_actions_json TEXT,
    test_plan_json TEXT,
    confidence_score DOUBLE,
    risk_level VARCHAR(20),
    requires_human_approval BOOLEAN NOT NULL DEFAULT TRUE,
    idempotency_key VARCHAR(120),
    requested_by VARCHAR(190),
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    error_message TEXT,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_ai_runs_ticket ON ticket_ai_runs (ticket_id);
CREATE INDEX idx_ai_runs_status ON ticket_ai_runs (status);
CREATE INDEX idx_ai_runs_idem ON ticket_ai_runs (idempotency_key);

CREATE TABLE IF NOT EXISTS ticket_ai_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ai_run_id BIGINT NOT NULL,
    event_type VARCHAR(60) NOT NULL,
    message TEXT NOT NULL,
    metadata_json TEXT,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_ai_events_run ON ticket_ai_events (ai_run_id);

CREATE TABLE IF NOT EXISTS ticket_test_runs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ai_run_id BIGINT NOT NULL,
    test_type VARCHAR(60) NOT NULL,
    command_key VARCHAR(80) NOT NULL,
    status VARCHAR(40) NOT NULL,
    commit_sha VARCHAR(64),
    duration_ms BIGINT,
    summary TEXT,
    logs_reference VARCHAR(255),
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL
);

CREATE INDEX idx_ai_test_runs_run ON ticket_test_runs (ai_run_id);

CREATE TABLE IF NOT EXISTS ticket_ai_artifacts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ai_run_id BIGINT NOT NULL,
    artifact_type VARCHAR(60) NOT NULL,
    file_name VARCHAR(180) NOT NULL,
    storage_reference VARCHAR(500) NOT NULL,
    checksum VARCHAR(128),
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_ai_artifacts_run ON ticket_ai_artifacts (ai_run_id);

CREATE TABLE IF NOT EXISTS ticket_approvals (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NOT NULL,
    ai_run_id BIGINT NOT NULL,
    reviewer_email VARCHAR(190) NOT NULL,
    decision VARCHAR(30) NOT NULL,
    comment TEXT,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_ai_approvals_ticket ON ticket_approvals (ticket_id);
CREATE INDEX idx_ai_approvals_run ON ticket_approvals (ai_run_id);

CREATE TABLE IF NOT EXISTS ticket_ai_patches (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ai_run_id BIGINT NOT NULL,
    branch_name VARCHAR(160),
    base_commit_sha VARCHAR(64),
    commit_sha VARCHAR(64),
    diff_content TEXT,
    changed_files_json TEXT,
    explanation TEXT,
    patch_checksum VARCHAR(128),
    pull_request_url VARCHAR(500),
    pull_request_status VARCHAR(40),
    scope_validated BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_ai_patches_run ON ticket_ai_patches (ai_run_id);
