ALTER TABLE ticket_test_runs
    ADD COLUMN exit_code INT NULL,
    ADD COLUMN cleanup_success BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN stdout_log TEXT NULL,
    ADD COLUMN stderr_log TEXT NULL;

ALTER TABLE ticket_ai_runs
    ADD COLUMN repository_name VARCHAR(120) NULL,
    ADD COLUMN branch_name VARCHAR(160) NULL,
    ADD COLUMN commit_sha VARCHAR(64) NULL,
    ADD COLUMN resolved_at TIMESTAMP NULL;
