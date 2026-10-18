-- M3Y-2B: human-confirmed ledger soft retirement and rollback evidence.
-- Execution snapshots contain safe catalog state and opaque location digests only.

ALTER TABLE data_storage_reconciliation_batches
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER blocked_count;

CREATE TABLE data_storage_reconciliation_executions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    batch_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    item_count INT NOT NULL DEFAULT 0,
    execution_note VARCHAR(512) NULL,
    failure_code VARCHAR(128) NULL,
    failure_reason VARCHAR(512) NULL,
    executed_by BIGINT NOT NULL,
    executed_at TIMESTAMP NULL,
    rollback_request_id CHAR(36) NULL,
    rollback_request_hash CHAR(64) NULL,
    rollback_note VARCHAR(512) NULL,
    rolled_back_by BIGINT NULL,
    rolled_back_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_reconciliation_execution_request (request_id),
    UNIQUE KEY uk_reconciliation_execution_rollback_request (rollback_request_id),
    KEY idx_reconciliation_execution_batch_status (batch_id, status, id),
    KEY idx_reconciliation_execution_project_created (project_id, created_at),
    CONSTRAINT fk_reconciliation_execution_batch
        FOREIGN KEY (batch_id) REFERENCES data_storage_reconciliation_batches (id),
    CONSTRAINT fk_reconciliation_execution_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_reconciliation_execution_executed_by
        FOREIGN KEY (executed_by) REFERENCES core_users (id),
    CONSTRAINT fk_reconciliation_execution_rolled_back_by
        FOREIGN KEY (rolled_back_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_storage_reconciliation_execution_items (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    execution_id BIGINT NOT NULL,
    governance_item_id BIGINT NOT NULL,
    source_file_id BIGINT NOT NULL,
    candidate_file_id BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    source_asset_uuid CHAR(36) NOT NULL,
    source_file_name VARCHAR(255) NOT NULL,
    candidate_asset_uuid CHAR(36) NOT NULL,
    candidate_file_name VARCHAR(255) NOT NULL,
    source_checksum VARCHAR(128) NULL,
    candidate_checksum VARCHAR(128) NULL,
    source_size_bytes BIGINT NOT NULL,
    candidate_size_bytes BIGINT NOT NULL,
    evidence_hash CHAR(64) NOT NULL,
    source_location_digest CHAR(64) NOT NULL,
    candidate_location_digest CHAR(64) NOT NULL,
    source_state_before VARCHAR(32) NOT NULL,
    source_missing_count_before INT NOT NULL,
    source_state_updated_at_before TIMESTAMP NULL,
    source_deleted_before TINYINT NOT NULL,
    source_delete_token_before BIGINT NOT NULL,
    source_updated_by_before BIGINT NULL,
    source_updated_at_before TIMESTAMP NOT NULL,
    candidate_updated_at_before TIMESTAMP NOT NULL,
    governance_item_version_before BIGINT NOT NULL,
    retired_state_updated_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_reconciliation_execution_item (execution_id, governance_item_id),
    KEY idx_reconciliation_execution_item_source (source_file_id),
    KEY idx_reconciliation_execution_item_candidate (candidate_file_id),
    CONSTRAINT fk_reconciliation_execution_item_execution
        FOREIGN KEY (execution_id) REFERENCES data_storage_reconciliation_executions (id),
    CONSTRAINT fk_reconciliation_execution_item_governance
        FOREIGN KEY (governance_item_id) REFERENCES data_storage_reconciliation_items (id),
    CONSTRAINT fk_reconciliation_execution_item_source
        FOREIGN KEY (source_file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_reconciliation_execution_item_candidate
        FOREIGN KEY (candidate_file_id) REFERENCES data_file_resources (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
