-- MAIN-DIRECTORY: materialize legacy logical paths into the existing DataHub
-- directory ledger. This migration is a candidate only; it does not switch any
-- project to projected reads and it stores no physical NAS or object location.
-- directory_identity_digest is the immutable persisted-node D:id identity.
-- legacy_alias_digest preserves the pre-projection P:path handle for the first
-- materialization of a legacy path. Tombstones prevent delete/recreate from
-- reusing an old client handle.

ALTER TABLE data_project_storage_workspaces
    ADD COLUMN directory_projection_state VARCHAR(32) NOT NULL DEFAULT 'FALLBACK'
        AFTER workspace_status,
    ADD COLUMN directory_projection_generation BIGINT NOT NULL DEFAULT 0
        AFTER directory_projection_state,
    ADD COLUMN directory_projection_completed_at TIMESTAMP NULL
        AFTER directory_projection_generation,
    ADD KEY idx_project_workspace_directory_projection (
        directory_projection_state, project_id
    ),
    ADD CONSTRAINT chk_project_workspace_directory_projection_state CHECK (
        directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE')
    );

ALTER TABLE data_nas_directory_records
    ADD COLUMN legacy_identity_source VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STORED_ID'
        AFTER directory_mode,
    ADD COLUMN directory_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER legacy_identity_source,
    ADD COLUMN legacy_alias_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER directory_identity_digest,
    ADD KEY idx_nas_directory_legacy_identity (
        project_id, legacy_identity_source, status, parent_id
    ),
    ADD KEY idx_nas_directory_parent_active (
        parent_id, project_id, status, deleted, delete_token
    ),
    ADD CONSTRAINT chk_nas_directory_legacy_identity_source CHECK (
        legacy_identity_source IN ('STORED_ID', 'LEGACY_PATH')
    ),
    ADD CONSTRAINT chk_nas_directory_identity_digest CHECK (
        directory_identity_digest IS NULL
        OR REGEXP_LIKE(directory_identity_digest, '^[0-9a-f]{64}$', 'c')
    ),
    ADD CONSTRAINT chk_nas_directory_legacy_alias_digest CHECK (
        legacy_alias_digest IS NULL
        OR REGEXP_LIKE(legacy_alias_digest, '^[0-9a-f]{64}$', 'c')
    );

UPDATE data_nas_directory_records directory
JOIN data_project_storage_workspaces workspace
  ON workspace.project_id = directory.project_id
 AND workspace.deleted = 0
SET directory.directory_identity_digest =
        SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)
WHERE directory.directory_identity_digest IS NULL;

ALTER TABLE data_nas_directory_records
    ADD UNIQUE KEY uk_nas_directory_project_identity (
        project_id, directory_identity_digest
    ),
    ADD UNIQUE KEY uk_nas_directory_project_legacy_alias (
        project_id, legacy_alias_digest
    );

CREATE TABLE data_legacy_directory_identity_tombstones (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    alias_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_directory_id BIGINT NULL,
    tombstoned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_legacy_directory_identity_tombstone (project_id, alias_digest),
    KEY idx_legacy_directory_identity_original (project_id, original_directory_id),
    CONSTRAINT fk_legacy_directory_identity_tombstone_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_legacy_directory_identity_tombstone_digest CHECK (
        REGEXP_LIKE(alias_digest, '^[0-9a-f]{64}$', 'c')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_legacy_directory_projection_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    projection_generation BIGINT NOT NULL DEFAULT 0,
    projection_status VARCHAR(32) NOT NULL DEFAULT 'FALLBACK',
    cursor_file_id BIGINT NOT NULL DEFAULT 0,
    scan_upper_file_id BIGINT NOT NULL DEFAULT 0,
    mapping_roots_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_owner VARCHAR(128) NULL,
    lease_until TIMESTAMP NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP NULL,
    eligible_file_count BIGINT NOT NULL DEFAULT 0,
    bound_file_count BIGINT NOT NULL DEFAULT 0,
    uncovered_file_count BIGINT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(64) NULL,
    last_error_message VARCHAR(512) NULL,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    last_checkpoint_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    UNIQUE KEY uk_legacy_directory_projection_project (project_id),
    KEY idx_legacy_directory_projection_queue (
        projection_status, next_retry_at, lease_until, project_id
    ),
    CONSTRAINT fk_legacy_directory_projection_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_legacy_directory_projection_status CHECK (
        projection_status IN (
            'FALLBACK', 'RUNNING', 'READY', 'STALE', 'RETRYABLE_FAILED'
        )
    ),
    CONSTRAINT chk_legacy_directory_projection_counts CHECK (
        eligible_file_count >= 0
        AND bound_file_count >= 0
        AND uncovered_file_count >= 0
        AND bound_file_count <= eligible_file_count
        AND uncovered_file_count <= eligible_file_count
    ),
    CONSTRAINT chk_legacy_directory_projection_mapping_digest CHECK (
        mapping_roots_digest IS NULL
        OR REGEXP_LIKE(mapping_roots_digest, '^[0-9a-f]{64}$', 'c')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO data_legacy_directory_projection_jobs (
    project_id, projection_generation, projection_status,
    cursor_file_id, scan_upper_file_id,
    eligible_file_count, bound_file_count, uncovered_file_count,
    created_by, updated_by
)
SELECT
    workspace.project_id,
    workspace.directory_projection_generation,
    workspace.directory_projection_state,
    0,
    0,
    0,
    0,
    0,
    workspace.created_by,
    workspace.updated_by
FROM data_project_storage_workspaces workspace
WHERE workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0;

-- O(1) dirty sentinel for projected reads. Query paths trust only workspace
-- READY; all source/ledger mutations that can invalidate that promise demote
-- the workspace without running a per-request full-table drift scan.
DELIMITER $$
CREATE TRIGGER trg_v82_workspace_projection_update_stale
BEFORE UPDATE ON data_project_storage_workspaces
FOR EACH ROW
BEGIN
    -- Opaque directory handles are SHA(namespace:D:id). Re-keying an existing
    -- workspace in place would make every immutable persisted identity
    -- unrecoverable. A future namespace rotation must create a new identity
    -- generation/workspace explicitly instead of mutating this one.
    IF NOT (BINARY OLD.namespace_key <=> BINARY NEW.namespace_key) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'workspace namespace is immutable';
    END IF;

    IF OLD.directory_projection_state IN ('RUNNING', 'READY')
       AND (
           NOT (OLD.root_directory_id <=> NEW.root_directory_id)
           OR NOT (OLD.storage_mode <=> NEW.storage_mode)
       ) THEN
        SET NEW.directory_projection_state = 'STALE';
        SET NEW.directory_projection_completed_at = NULL;
    END IF;
END$$
DELIMITER ;

CREATE TRIGGER trg_v82_file_projection_insert_stale
AFTER INSERT ON data_file_resources
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = NEW.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');

CREATE TRIGGER trg_v82_file_projection_update_stale
AFTER UPDATE ON data_file_resources
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
          AND (
              workspace.directory_projection_state = 'READY'
              OR OLD.project_id <> NEW.project_id
              OR NOT (BINARY OLD.original_name <=> BINARY NEW.original_name)
              OR NOT (BINARY OLD.logical_path <=> BINARY NEW.logical_path)
              OR OLD.deleted <> NEW.deleted
              OR OLD.delete_token <> NEW.delete_token
              OR NOT (OLD.process_status <=> NEW.process_status)
              OR NOT (
                  OLD.logical_quarantine_record_id
                  <=> NEW.logical_quarantine_record_id
              )
          )
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
          AND (
              workspace.directory_projection_state = 'READY'
              OR OLD.project_id <> NEW.project_id
              OR NOT (BINARY OLD.original_name <=> BINARY NEW.original_name)
              OR NOT (BINARY OLD.logical_path <=> BINARY NEW.logical_path)
              OR OLD.deleted <> NEW.deleted
              OR OLD.delete_token <> NEW.delete_token
              OR NOT (OLD.process_status <=> NEW.process_status)
              OR NOT (
                  OLD.logical_quarantine_record_id
                  <=> NEW.logical_quarantine_record_id
              )
          )
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id IN (OLD.project_id, NEW.project_id)
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE')
  AND (
      OLD.project_id <> NEW.project_id
      OR NOT (BINARY OLD.original_name <=> BINARY NEW.original_name)
      OR NOT (BINARY OLD.logical_path <=> BINARY NEW.logical_path)
      OR OLD.deleted <> NEW.deleted
      OR OLD.delete_token <> NEW.delete_token
      OR NOT (OLD.process_status <=> NEW.process_status)
      OR NOT (OLD.logical_quarantine_record_id <=> NEW.logical_quarantine_record_id)
      OR NOT (OLD.logical_directory_id <=> NEW.logical_directory_id)
  );

CREATE TRIGGER trg_v82_file_projection_delete_stale
AFTER DELETE ON data_file_resources
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = OLD.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');

DELIMITER $$
CREATE TRIGGER trg_v82_directory_identity_immutable
BEFORE UPDATE ON data_nas_directory_records
FOR EACH ROW
BEGIN
    IF NOT (
        BINARY OLD.legacy_identity_source
        <=> BINARY NEW.legacy_identity_source
    ) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'directory identity source is immutable';
    END IF;
    IF OLD.directory_identity_digest IS NOT NULL
       AND NOT (
           BINARY OLD.directory_identity_digest
           <=> BINARY NEW.directory_identity_digest
       ) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'directory identity digest is immutable';
    END IF;
    IF OLD.legacy_alias_digest IS NOT NULL
       AND NOT (
           BINARY OLD.legacy_alias_digest
           <=> BINARY NEW.legacy_alias_digest
       ) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'directory legacy alias digest is immutable';
    END IF;
END$$
DELIMITER ;

DELIMITER $$
CREATE TRIGGER trg_v82_directory_alias_update_tombstone
AFTER UPDATE ON data_nas_directory_records
FOR EACH ROW
BEGIN
    IF OLD.legacy_alias_digest IS NOT NULL
       AND OLD.status = 'ACTIVE'
       AND OLD.deleted = 0
       AND OLD.delete_token = 0
       AND (
           NEW.status <> 'ACTIVE'
           OR NEW.deleted <> 0
           OR NEW.delete_token <> 0
       ) THEN
        INSERT IGNORE INTO data_legacy_directory_identity_tombstones (
            project_id, alias_digest, original_directory_id
        ) VALUES (
            OLD.project_id, OLD.legacy_alias_digest, OLD.id
        );
    ELSEIF NEW.legacy_alias_digest IS NOT NULL
       AND NEW.status = 'ACTIVE'
       AND NEW.deleted = 0
       AND NEW.delete_token = 0
       AND (
           OLD.status <> 'ACTIVE'
           OR OLD.deleted <> 0
           OR OLD.delete_token <> 0
       ) THEN
        DELETE FROM data_legacy_directory_identity_tombstones
        WHERE project_id = NEW.project_id
          AND alias_digest = NEW.legacy_alias_digest
          AND original_directory_id = NEW.id;
    END IF;
END$$

CREATE TRIGGER trg_v82_directory_alias_delete_tombstone
BEFORE DELETE ON data_nas_directory_records
FOR EACH ROW
BEGIN
    IF OLD.legacy_alias_digest IS NOT NULL THEN
        INSERT IGNORE INTO data_legacy_directory_identity_tombstones (
            project_id, alias_digest, original_directory_id
        ) VALUES (
            OLD.project_id, OLD.legacy_alias_digest, OLD.id
        );
    END IF;
END$$
DELIMITER ;

CREATE TRIGGER trg_v82_directory_projection_insert_stale
AFTER INSERT ON data_nas_directory_records
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = NEW.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');

CREATE TRIGGER trg_v82_directory_projection_update_stale
AFTER UPDATE ON data_nas_directory_records
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id IN (OLD.project_id, NEW.project_id)
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE')
  AND (
      OLD.project_id <> NEW.project_id
      OR NOT (OLD.parent_id <=> NEW.parent_id)
      OR NOT (BINARY OLD.relative_path <=> BINARY NEW.relative_path)
      OR NOT (BINARY OLD.display_name <=> BINARY NEW.display_name)
      OR NOT (
          BINARY OLD.parent_relative_path
          <=> BINARY NEW.parent_relative_path
      )
      OR OLD.sort_order <> NEW.sort_order
      OR NOT (OLD.directory_mode <=> NEW.directory_mode)
      OR OLD.root_node <> NEW.root_node
      OR NOT (OLD.status <=> NEW.status)
      OR OLD.deleted <> NEW.deleted
      OR OLD.delete_token <> NEW.delete_token
  );

CREATE TRIGGER trg_v82_directory_projection_delete_stale
AFTER DELETE ON data_nas_directory_records
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state = 'READY' THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = OLD.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');

CREATE TRIGGER trg_v82_mapping_projection_insert_stale
AFTER INSERT ON data_asset_project_path_mappings
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = NEW.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');

CREATE TRIGGER trg_v82_mapping_projection_update_stale
AFTER UPDATE ON data_asset_project_path_mappings
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id IN (OLD.project_id, NEW.project_id)
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE')
  AND (
      OLD.project_id <> NEW.project_id
      OR NOT (BINARY OLD.nas_path <=> BINARY NEW.nas_path)
      OR OLD.enabled <> NEW.enabled
      OR OLD.deleted <> NEW.deleted
  );

CREATE TRIGGER trg_v82_mapping_projection_delete_stale
AFTER DELETE ON data_asset_project_path_mappings
FOR EACH ROW
UPDATE data_project_storage_workspaces workspace
SET workspace.directory_projection_state = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN 'STALE'
        ELSE workspace.directory_projection_state
    END,
    workspace.directory_projection_completed_at = CASE
        WHEN workspace.directory_projection_state IN ('RUNNING', 'READY')
        THEN NULL
        ELSE workspace.directory_projection_completed_at
    END,
    workspace.row_version = workspace.row_version + 1
WHERE workspace.project_id = OLD.project_id
  AND workspace.storage_mode = 'LEGACY_HYBRID'
  AND workspace.deleted = 0
  AND workspace.directory_projection_state IN ('FALLBACK', 'RUNNING', 'READY', 'STALE');
