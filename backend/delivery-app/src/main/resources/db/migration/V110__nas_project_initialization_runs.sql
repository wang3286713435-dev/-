-- Candidate-only orchestration after the existing V109 read indexes.
CREATE TABLE data_nas_initialization_roots (
    project_id BIGINT NOT NULL PRIMARY KEY,
    project_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mapping_id BIGINT NOT NULL,
    mapping_path_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    root_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_version VARCHAR(64) NOT NULL,
    latest_generation BIGINT UNSIGNED NOT NULL DEFAULT 0,
    published_generation BIGINT UNSIGNED NOT NULL DEFAULT 0,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_nas_initialization_project_handle (project_handle),
    CONSTRAINT fk_nas_initialization_project FOREIGN KEY (project_id) REFERENCES core_projects(id),
    CONSTRAINT fk_nas_initialization_mapping FOREIGN KEY (mapping_id) REFERENCES data_asset_project_path_mappings(id),
    CONSTRAINT ck_nas_initialization_generations CHECK (published_generation <= latest_generation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE data_nas_initialization_runs (
    run_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    project_id BIGINT NOT NULL,
    generation BIGINT UNSIGNED NOT NULL,
    mode VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'QUEUED',
    phase VARCHAR(16) NOT NULL DEFAULT 'DISCOVER',
    root_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_version VARCHAR(64) NOT NULL,
    idempotency_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_by BIGINT NOT NULL,
    observed_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    eligible_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    objectified_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    verified_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    excluded_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    waiting_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    problem_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    observed_bytes BIGINT UNSIGNED NOT NULL DEFAULT 0,
    verified_bytes BIGINT UNSIGNED NOT NULL DEFAULT 0,
    inventory_complete TINYINT(1) NOT NULL DEFAULT 0,
    total_file_count BIGINT UNSIGNED NULL,
    total_size_bytes BIGINT UNSIGNED NULL,
    transferred_bytes BIGINT UNSIGNED NULL,
    checkpoint_cursor VARCHAR(2048) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    directory_manifest_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    lease_token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    worker_handle VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    active_project_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN status IN ('QUEUED','RUNNING','PAUSING','PAUSED') THEN project_id ELSE NULL END
    ) VIRTUAL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_nas_initialization_generation (project_id,generation),
    UNIQUE KEY uk_nas_initialization_active_project (active_project_id),
    UNIQUE KEY uk_nas_initialization_idempotency (project_id,requested_by,idempotency_digest),
    KEY idx_nas_initialization_claim (status,lease_expires_at,created_at),
    CONSTRAINT fk_nas_initialization_run_project FOREIGN KEY (project_id) REFERENCES data_nas_initialization_roots(project_id),
    CONSTRAINT fk_nas_initialization_run_operator FOREIGN KEY (requested_by) REFERENCES core_users(id),
    CONSTRAINT ck_nas_initialization_mode CHECK (mode IN ('INITIALIZE','REBUILD','RECONCILE')),
    CONSTRAINT ck_nas_initialization_status CHECK (status IN ('QUEUED','RUNNING','PAUSING','PAUSED','CANCELLED','FAILED','COMPLETED','COMPLETED_WITH_ISSUES')),
    CONSTRAINT ck_nas_initialization_phase CHECK (phase IN ('DISCOVER','INVENTORY','STABILIZE','RECONCILE','OBJECTIFY','VERIFY','SWITCH','HEALTHY')),
    CONSTRAINT ck_nas_initialization_counts CHECK (
        eligible_count <= observed_count AND objectified_count <= eligible_count
        AND verified_count <= objectified_count AND excluded_count <= observed_count - eligible_count
        AND waiting_count <= observed_count - eligible_count - excluded_count
        AND problem_count <= eligible_count AND verified_bytes <= observed_bytes
    ),
    CONSTRAINT ck_nas_initialization_inventory_totals CHECK (
        (inventory_complete=0 AND total_file_count IS NULL AND total_size_bytes IS NULL AND transferred_bytes IS NULL)
        OR (inventory_complete=1 AND total_file_count IS NOT NULL AND total_size_bytes IS NOT NULL
            AND verified_count<=total_file_count AND verified_bytes<=total_size_bytes
            AND (transferred_bytes IS NULL OR transferred_bytes<=total_size_bytes))
    ),
    CONSTRAINT ck_nas_initialization_lease CHECK (
        (lease_token_digest IS NULL AND lease_expires_at IS NULL AND worker_handle IS NULL)
        OR (status IN ('RUNNING','PAUSING') AND lease_token_digest IS NOT NULL AND lease_expires_at IS NOT NULL AND worker_handle IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE data_nas_initialization_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    run_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_row_version BIGINT UNSIGNED NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    actor_id BIGINT NULL,
    details_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_nas_initialization_event_version (run_handle,run_row_version),
    CONSTRAINT fk_nas_initialization_event_run FOREIGN KEY (run_handle) REFERENCES data_nas_initialization_runs(run_handle),
    CONSTRAINT fk_nas_initialization_event_actor FOREIGN KEY (actor_id) REFERENCES core_users(id),
    CONSTRAINT ck_nas_initialization_event CHECK (event_type IN ('STARTED','CANCELLED','PAUSED','RESUMED','LEASE_ACQUIRED','CHECKPOINT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
