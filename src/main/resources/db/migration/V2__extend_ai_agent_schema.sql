ALTER TABLE ticket_test_runs ADD COLUMN exit_code INT NULL;
ALTER TABLE ticket_test_runs ADD COLUMN cleanup_success BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE ticket_test_runs ADD COLUMN stdout_log TEXT NULL;
ALTER TABLE ticket_test_runs ADD COLUMN stderr_log TEXT NULL;

ALTER TABLE ticket_ai_runs ADD COLUMN repository_name VARCHAR(120) NULL;
ALTER TABLE ticket_ai_runs ADD COLUMN branch_name VARCHAR(160) NULL;
ALTER TABLE ticket_ai_runs ADD COLUMN commit_sha VARCHAR(64) NULL;
ALTER TABLE ticket_ai_runs ADD COLUMN resolved_at TIMESTAMP NULL;
