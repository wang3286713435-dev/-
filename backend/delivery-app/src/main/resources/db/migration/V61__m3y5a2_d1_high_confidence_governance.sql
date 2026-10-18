-- M3Y-5A2-D1: durable evidence for post-scan source governance.
-- Raw source locators stay in protected source/candidate tables. Governance
-- execution snapshots and API responses contain only digests and opaque ids.

ALTER TABLE data_file_source_governance_items
    ADD COLUMN candidate_identity_hash CHAR(64) NULL AFTER observed_path_digest,
    ADD COLUMN rule_version VARCHAR(32) NOT NULL DEFAULT 'M3Y5A2-D1-R1'
        AFTER evidence_hash,
    ADD COLUMN aggregation_key CHAR(64) NULL AFTER rule_version,
    ADD COLUMN disposition VARCHAR(32) NOT NULL DEFAULT 'GOVERNANCE_REQUIRED'
        AFTER aggregation_key,
    ADD COLUMN confidence VARCHAR(32) NOT NULL DEFAULT 'UNVERIFIED'
        AFTER disposition,
    ADD COLUMN observed_mtime_millis BIGINT NOT NULL DEFAULT 0
        AFTER observed_size_bytes,
    ADD COLUMN stable_observation_count INT NOT NULL DEFAULT 0
        AFTER observed_checksum,
    ADD COLUMN latest_scan_task_id BIGINT NULL AFTER stable_observation_count,
    ADD COLUMN latest_scan_candidate_id BIGINT NULL AFTER latest_scan_task_id,
    ADD COLUMN last_evidence_at TIMESTAMP NULL AFTER latest_scan_candidate_id,
    ADD COLUMN applied_action VARCHAR(32) NULL AFTER reviewed_at,
    ADD COLUMN applied_by BIGINT NULL AFTER applied_action,
    ADD COLUMN applied_at TIMESTAMP NULL AFTER applied_by,
    ADD COLUMN execution_snapshot_json JSON NULL AFTER applied_at,
    ADD COLUMN rollback_snapshot_json JSON NULL AFTER execution_snapshot_json;

UPDATE data_file_source_governance_items
SET candidate_identity_hash = SHA2(CONCAT_WS(
        '|',
        project_id,
        COALESCE(mapping_id, 0),
        observed_path_digest
    ), 256),
    aggregation_key = SHA2(CONCAT_WS(
        '|',
        project_id,
        evidence_kind,
        SHA2(CONCAT_WS(
            '|',
            project_id,
            COALESCE(mapping_id, 0),
            observed_path_digest
        ), 256),
        COALESCE(CAST(candidate_binding_ids_json AS CHAR), '[]'),
        'M3Y5A2-D1-R1'
    ), 256),
    last_evidence_at = COALESCE(updated_at, created_at);

ALTER TABLE data_file_source_governance_items
    MODIFY COLUMN candidate_identity_hash CHAR(64) NOT NULL,
    MODIFY COLUMN aggregation_key CHAR(64) NOT NULL,
    ADD KEY idx_source_gov_group (
        project_id, governance_status, disposition, aggregation_key, id
    ),
    ADD KEY idx_source_gov_candidate (
        project_id, candidate_identity_hash, governance_status, id
    ),
    ADD KEY idx_source_gov_latest_scan (latest_scan_task_id, latest_scan_candidate_id),
    ADD CONSTRAINT fk_source_gov_latest_scan_task
        FOREIGN KEY (latest_scan_task_id) REFERENCES data_asset_scan_tasks (id),
    ADD CONSTRAINT fk_source_gov_latest_candidate
        FOREIGN KEY (latest_scan_candidate_id) REFERENCES data_asset_scan_candidates (id),
    ADD CONSTRAINT fk_source_gov_applied_by
        FOREIGN KEY (applied_by) REFERENCES core_users (id);

CREATE TABLE data_file_source_governance_observations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    governance_item_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    mapping_id BIGINT NULL,
    scan_task_id BIGINT NOT NULL,
    scan_candidate_id BIGINT NULL,
    candidate_identity_hash CHAR(64) NOT NULL,
    observed_path_digest CHAR(64) NOT NULL,
    observed_size_bytes BIGINT NOT NULL,
    observed_mtime_millis BIGINT NOT NULL,
    full_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    complete_recursive_scan TINYINT NOT NULL DEFAULT 0,
    successful_scan TINYINT NOT NULL DEFAULT 0,
    lifecycle_active TINYINT NOT NULL DEFAULT 0,
    business_reference_count BIGINT NOT NULL DEFAULT 0,
    active_path_count INT NOT NULL DEFAULT 0,
    source_binding_row_version BIGINT NULL,
    evidence_hash CHAR(64) NOT NULL,
    observed_at TIMESTAMP NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_source_gov_observation_task (governance_item_id, scan_task_id),
    KEY idx_source_gov_observation_stability (
        project_id, candidate_identity_hash, successful_scan, observed_at
    ),
    KEY idx_source_gov_observation_candidate (scan_candidate_id),
    CONSTRAINT chk_source_gov_observation_sha256
        CHECK (full_checksum IS NULL OR full_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT fk_source_gov_observation_item
        FOREIGN KEY (governance_item_id) REFERENCES data_file_source_governance_items (id),
    CONSTRAINT fk_source_gov_observation_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_source_gov_observation_mapping
        FOREIGN KEY (mapping_id) REFERENCES data_asset_project_path_mappings (id),
    CONSTRAINT fk_source_gov_observation_task
        FOREIGN KEY (scan_task_id) REFERENCES data_asset_scan_tasks (id),
    CONSTRAINT fk_source_gov_observation_candidate
        FOREIGN KEY (scan_candidate_id) REFERENCES data_asset_scan_candidates (id),
    CONSTRAINT fk_source_gov_observation_created_by
        FOREIGN KEY (created_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_source_governance_executions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    governance_item_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    action VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL,
    rule_version VARCHAR(32) NOT NULL,
    evidence_hash CHAR(64) NOT NULL,
    aggregation_key CHAR(64) NOT NULL,
    expected_item_row_version BIGINT NOT NULL,
    before_snapshot_json JSON NOT NULL,
    after_snapshot_json JSON NULL,
    rollback_snapshot_json JSON NULL,
    failure_code VARCHAR(64) NULL,
    failure_reason VARCHAR(512) NULL,
    executed_by BIGINT NOT NULL,
    executed_at TIMESTAMP NULL,
    rolled_back_by BIGINT NULL,
    rolled_back_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_source_gov_execution_request (request_id),
    KEY idx_source_gov_execution_item (governance_item_id, status, id),
    KEY idx_source_gov_execution_project (project_id, created_at),
    CONSTRAINT fk_source_gov_execution_item
        FOREIGN KEY (governance_item_id) REFERENCES data_file_source_governance_items (id),
    CONSTRAINT fk_source_gov_execution_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_source_gov_execution_executed_by
        FOREIGN KEY (executed_by) REFERENCES core_users (id),
    CONSTRAINT fk_source_gov_execution_rolled_back_by
        FOREIGN KEY (rolled_back_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
