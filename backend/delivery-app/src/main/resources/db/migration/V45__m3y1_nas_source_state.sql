-- M3Y-1: conservative NAS ledger source state.
-- Historical rows remain active until complete successful scans provide evidence.

ALTER TABLE data_file_resources
    ADD COLUMN source_state VARCHAR(32) NOT NULL DEFAULT 'SOURCE_ACTIVE' AFTER last_verified_at,
    ADD COLUMN source_missing_count INT NOT NULL DEFAULT 0 AFTER source_state,
    ADD COLUMN source_state_updated_at TIMESTAMP NULL AFTER source_missing_count;

UPDATE data_file_resources
SET source_state = 'SOURCE_ACTIVE',
    source_missing_count = 0,
    source_state_updated_at = COALESCE(last_verified_at, updated_at)
WHERE deleted = 0;

CREATE INDEX idx_data_file_project_source_state
    ON data_file_resources (project_id, source_state, source_missing_count, deleted);
