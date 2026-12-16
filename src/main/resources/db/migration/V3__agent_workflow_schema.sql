-- Autonomous workflow: admin answers carried across runs, per-repository branches / PRs / merge / deployment state.
ALTER TABLE ticket_ai_runs ADD COLUMN admin_context TEXT NULL;

ALTER TABLE ticket_ai_patches ADD COLUMN repository_name VARCHAR(120) NULL;
ALTER TABLE ticket_ai_patches ADD COLUMN pull_request_number INT NULL;
ALTER TABLE ticket_ai_patches ADD COLUMN merge_commit_sha VARCHAR(64) NULL;
ALTER TABLE ticket_ai_patches ADD COLUMN merge_status VARCHAR(40) NULL;
ALTER TABLE ticket_ai_patches ADD COLUMN deploy_status VARCHAR(40) NULL;
ALTER TABLE ticket_ai_patches ADD COLUMN deploy_detail TEXT NULL;
