-- Collaboration file-manager M2 persistence only. Workers and physical
-- artifact cleanup are intentionally outside this migration.

-- M2 adds ordinary-file current-version switching and ZIP preparation to the
-- same active internal system roles that received M1 file-manager commands.
-- Observer, external, custom and disabled roles are deliberately unchanged.
INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT
    role.project_id,
    role.id,
    'FILE',
    action.action_code,
    'PROJECT',
    role.created_by
FROM collab_roles role
CROSS JOIN (
    SELECT 'SWITCH_CURRENT' AS action_code
    UNION ALL SELECT 'ZIP'
) action
WHERE role.role_type = 'SYSTEM'
  AND role.status = 'ACTIVE'
  AND role.code IN (
      'PROJECT_OWNER',
      'DISCIPLINE_LEAD',
      'PARTICIPANT',
      'REVIEWER',
      'DOCUMENT_CONTROLLER',
      'BIM_LEAD'
  )
ON DUPLICATE KEY UPDATE
    data_scope = 'PROJECT';

ALTER TABLE data_file_resources
    ADD COLUMN current_revision_epoch BIGINT NOT NULL DEFAULT 0 AFTER row_version,
    ADD COLUMN lifecycle_epoch BIGINT NOT NULL DEFAULT 0 AFTER current_revision_epoch,
    ADD CONSTRAINT chk_file_current_revision_epoch CHECK (current_revision_epoch >= 0),
    ADD CONSTRAINT chk_file_lifecycle_epoch CHECK (lifecycle_epoch >= 0);

ALTER TABLE data_asset_events
    ADD COLUMN event_idempotency_key VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NULL AFTER trace_id,
    ADD UNIQUE KEY uk_asset_event_project_idempotency (
        project_id, event_idempotency_key
    );

ALTER TABLE collab_asset_access_sessions
    ADD COLUMN selection_mode VARCHAR(24) NOT NULL DEFAULT 'FIXED_REVISION'
        AFTER action_code,
    ADD COLUMN current_revision_epoch BIGINT NULL AFTER selection_mode,
    ADD COLUMN lifecycle_epoch BIGINT NOT NULL DEFAULT 0 AFTER current_revision_epoch;

UPDATE collab_asset_access_sessions
SET status = 'REVOKED',
    revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
WHERE status = 'ACTIVE';

UPDATE collab_asset_access_sessions
SET selection_mode = CASE
        WHEN revision_id IS NOT NULL THEN 'FIXED_REVISION'
        ELSE 'LEGACY_EXACT'
    END;

ALTER TABLE collab_asset_access_sessions
    ADD CONSTRAINT chk_collab_asset_selection_mode CHECK (
        selection_mode IN ('CURRENT', 'FIXED_REVISION', 'LEGACY_EXACT')
    ),
    ADD CONSTRAINT chk_collab_asset_selection_epoch CHECK (
        (
            selection_mode = 'CURRENT'
            AND revision_id IS NOT NULL
            AND current_revision_epoch IS NOT NULL
            AND current_revision_epoch >= 0
        )
        OR
        (
            selection_mode = 'FIXED_REVISION'
            AND revision_id IS NOT NULL
            AND current_revision_epoch IS NULL
        )
        OR
        (
            selection_mode = 'LEGACY_EXACT'
            AND legacy_file_id IS NOT NULL
            AND current_revision_epoch IS NULL
        )
    ),
    ADD CONSTRAINT chk_collab_asset_lifecycle_epoch CHECK (lifecycle_epoch >= 0);

ALTER TABLE data_file_upload_entries
    ADD COLUMN expected_target_file_row_version BIGINT NULL AFTER target_file_id,
    ADD COLUMN upload_intent VARCHAR(24) NOT NULL DEFAULT 'CREATE_FILE'
        AFTER expected_target_file_row_version;

UPDATE data_file_upload_entries entry
JOIN data_file_upload_sessions session
  ON session.id = entry.session_id
JOIN data_file_resources file
  ON file.project_id = session.project_id
 AND file.id = entry.target_file_id
SET entry.upload_intent = 'CREATE_REVISION',
    entry.expected_target_file_row_version = file.row_version
WHERE entry.conflict_action = 'OVERWRITE';

ALTER TABLE data_file_upload_entries
    ADD KEY idx_file_upload_entry_exact_target (
        target_file_id, upload_intent, expected_target_file_row_version
    ),
    ADD CONSTRAINT chk_file_upload_entry_intent CHECK (
        upload_intent IN ('CREATE_FILE', 'CREATE_REVISION')
    ),
    ADD CONSTRAINT chk_file_upload_entry_exact_target CHECK (
        (
            upload_intent = 'CREATE_FILE'
            AND expected_target_file_row_version IS NULL
        )
        OR
        (
            upload_intent = 'CREATE_REVISION'
            AND target_file_id IS NOT NULL
            AND expected_target_file_row_version IS NOT NULL
            AND expected_target_file_row_version >= 0
        )
    );

ALTER TABLE data_nas_directory_records
    ADD UNIQUE KEY uk_nas_directory_project_id (project_id, id);

CREATE TABLE data_collaboration_file_tasks (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    task_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_by BIGINT NOT NULL,
    action_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    target_directory_id BIGINT NULL,
    target_name VARCHAR(255) NULL,
    expected_target_row_version BIGINT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    progress_current BIGINT NOT NULL DEFAULT 0,
    progress_total BIGINT NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_epoch BIGINT NOT NULL DEFAULT 0,
    lease_token CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at TIMESTAMP NULL,
    last_heartbeat_at TIMESTAMP NULL,
    recovery_count INT NOT NULL DEFAULT 0,
    result_storage_object_id BIGINT NULL,
    result_object_version_id BIGINT NULL,
    failure_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_message VARCHAR(1000) NULL,
    expires_at TIMESTAMP NULL,
    requested_at TIMESTAMP NOT NULL,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_file_task_uuid (task_uuid),
    UNIQUE KEY uk_collab_file_task_project_id (project_id, id),
    UNIQUE KEY uk_collab_file_task_idempotency (
        project_id, task_type, idempotency_key
    ),
    KEY idx_collab_file_task_claim (
        task_type, state, expires_at, requested_at, id
    ),
    KEY idx_collab_file_task_stale_lease (state, lease_expires_at, id),
    KEY idx_collab_file_task_requester (project_id, requested_by, requested_at),
    CONSTRAINT fk_collab_file_task_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_file_task_requester
        FOREIGN KEY (requested_by) REFERENCES core_users (id),
    CONSTRAINT fk_collab_file_task_target_directory
        FOREIGN KEY (project_id, target_directory_id)
        REFERENCES data_nas_directory_records (project_id, id),
    CONSTRAINT fk_collab_file_task_result_storage
        FOREIGN KEY (result_storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT fk_collab_file_task_result_object_version
        FOREIGN KEY (result_object_version_id) REFERENCES data_file_object_versions (id),
    CONSTRAINT chk_collab_file_task_type
        CHECK (task_type IN ('DIRECTORY_COPY', 'ZIP', 'BATCH')),
    CONSTRAINT chk_collab_file_task_state
        CHECK (state IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT chk_collab_file_task_request_hash
        CHECK (REGEXP_LIKE(request_hash, '^[0-9a-f]{64}$', 'c')),
    CONSTRAINT chk_collab_file_task_progress CHECK (
        progress_current >= 0
        AND progress_total > 0
        AND progress_current <= progress_total
    ),
    CONSTRAINT chk_collab_file_task_versions CHECK (
        row_version >= 0 AND lease_epoch >= 0 AND recovery_count >= 0
    ),
    CONSTRAINT chk_collab_file_task_lease CHECK (
        (
            state = 'RUNNING'
            AND lease_owner IS NOT NULL
            AND lease_token IS NOT NULL
            AND lease_expires_at IS NOT NULL
            AND last_heartbeat_at IS NOT NULL
            AND started_at IS NOT NULL
        )
        OR
        (
            state <> 'RUNNING'
            AND lease_owner IS NULL
            AND lease_token IS NULL
            AND lease_expires_at IS NULL
        )
    ),
    CONSTRAINT chk_collab_file_task_lease_token CHECK (
        lease_token IS NULL
        OR REGEXP_LIKE(lease_token, '^[0-9a-f]{64}$', 'c')
    ),
    CONSTRAINT chk_collab_file_task_failure CHECK (
        (state = 'FAILED' AND failure_code IS NOT NULL)
        OR (
            state = 'EXPIRED'
            AND (failure_code IS NOT NULL OR failure_message IS NULL)
        )
        OR (
            state NOT IN ('FAILED', 'EXPIRED')
            AND failure_code IS NULL
            AND failure_message IS NULL
        )
    ),
    CONSTRAINT chk_collab_file_task_completion CHECK (
        (state IN ('PENDING', 'RUNNING') AND completed_at IS NULL)
        OR (state IN ('SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED') AND completed_at IS NOT NULL)
    ),
    CONSTRAINT chk_collab_file_task_expiry CHECK (
        (
            task_type = 'ZIP'
            AND expires_at = TIMESTAMPADD(HOUR, 24, requested_at)
        )
        OR (task_type IN ('DIRECTORY_COPY', 'BATCH') AND expires_at IS NULL)
    ),
    CONSTRAINT chk_collab_file_task_result_binding CHECK (
        result_object_version_id IS NULL OR result_storage_object_id IS NOT NULL
    ),
    CONSTRAINT chk_collab_file_task_target CHECK (
        (
            task_type = 'ZIP'
            AND action_code IS NULL
            AND target_directory_id IS NULL
            AND target_name IS NULL
            AND expected_target_row_version IS NULL
        )
        OR
        (
            task_type = 'DIRECTORY_COPY'
            AND action_code = 'COPY'
            AND target_directory_id IS NOT NULL
            AND target_name IS NOT NULL
            AND target_name <> ''
            AND expected_target_row_version >= 0
        )
        OR
        (
            task_type = 'BATCH'
            AND action_code IN ('MOVE', 'COPY')
            AND target_directory_id IS NOT NULL
            AND expected_target_row_version >= 0
        )
        OR
        (
            task_type = 'BATCH'
            AND action_code = 'TRASH'
            AND target_directory_id IS NULL
            AND target_name IS NULL
            AND expected_target_row_version IS NULL
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_collaboration_file_task_items (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    ordinal INT NOT NULL,
    resource_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_file_id BIGINT NULL,
    source_directory_id BIGINT NULL,
    source_revision_id BIGINT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_size_bytes BIGINT NULL,
    relative_path VARCHAR(1024) NOT NULL,
    target_relative_path VARCHAR(1024) NULL,
    expected_row_version BIGINT NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    error_message VARCHAR(1000) NULL,
    result_file_id BIGINT NULL,
    result_directory_id BIGINT NULL,
    result_revision_id BIGINT NULL,
    result_storage_object_id BIGINT NULL,
    result_object_version_id BIGINT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_file_task_item_ordinal (task_id, ordinal),
    KEY idx_collab_file_task_item_state (task_id, state, ordinal),
    KEY idx_collab_file_task_item_source_file (
        project_id, source_file_id, source_revision_id
    ),
    KEY idx_collab_file_task_item_source_directory (project_id, source_directory_id),
    KEY idx_collab_file_task_item_result_file (
        project_id, result_file_id, result_revision_id
    ),
    KEY idx_collab_file_task_item_result_directory (project_id, result_directory_id),
    CONSTRAINT fk_collab_file_task_item_task
        FOREIGN KEY (project_id, task_id)
        REFERENCES data_collaboration_file_tasks (project_id, id),
    CONSTRAINT fk_collab_file_task_item_source_file
        FOREIGN KEY (project_id, source_file_id)
        REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_collab_file_task_item_source_directory
        FOREIGN KEY (project_id, source_directory_id)
        REFERENCES data_nas_directory_records (project_id, id),
    CONSTRAINT fk_collab_file_task_item_source_revision
        FOREIGN KEY (project_id, source_file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_collab_file_task_item_result_file
        FOREIGN KEY (project_id, result_file_id)
        REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_collab_file_task_item_result_directory
        FOREIGN KEY (project_id, result_directory_id)
        REFERENCES data_nas_directory_records (project_id, id),
    CONSTRAINT fk_collab_file_task_item_result_revision
        FOREIGN KEY (project_id, result_file_id, result_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_collab_file_task_item_result_storage
        FOREIGN KEY (result_storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT fk_collab_file_task_item_result_object_version
        FOREIGN KEY (result_file_id, result_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT chk_collab_file_task_item_ordinal CHECK (ordinal > 0),
    CONSTRAINT chk_collab_file_task_item_resource CHECK (
        (
            resource_type = 'FILE'
            AND source_file_id IS NOT NULL
            AND source_directory_id IS NULL
            AND source_revision_id IS NOT NULL
            AND source_checksum IS NOT NULL
            AND REGEXP_LIKE(source_checksum, '^[0-9a-f]{64}$', 'c')
            AND source_size_bytes IS NOT NULL
            AND source_size_bytes >= 0
        )
        OR
        (
            resource_type = 'DIRECTORY'
            AND source_file_id IS NULL
            AND source_directory_id IS NOT NULL
            AND source_revision_id IS NULL
            AND source_checksum IS NULL
            AND source_size_bytes IS NULL
        )
    ),
    CONSTRAINT chk_collab_file_task_item_relative_path CHECK (
        relative_path <> ''
        AND LEFT(relative_path, 1) <> '/'
        AND LOCATE(CHAR(92), relative_path) = 0
        AND NOT REGEXP_LIKE(relative_path, '(^|/)\\.\\.(/|$)', 'c')
    ),
    CONSTRAINT chk_collab_file_task_item_target_path CHECK (
        target_relative_path IS NULL
        OR (
            target_relative_path <> ''
            AND LEFT(target_relative_path, 1) <> '/'
            AND LOCATE(CHAR(92), target_relative_path) = 0
            AND NOT REGEXP_LIKE(target_relative_path, '(^|/)\\.\\.(/|$)', 'c')
        )
    ),
    CONSTRAINT chk_collab_file_task_item_version CHECK (
        expected_row_version >= 0 AND row_version >= 0
    ),
    CONSTRAINT chk_collab_file_task_item_state CHECK (
        state IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT chk_collab_file_task_item_error CHECK (
        (state = 'FAILED' AND error_code IS NOT NULL)
        OR (state <> 'FAILED' AND error_code IS NULL AND error_message IS NULL)
    ),
    CONSTRAINT chk_collab_file_task_item_completion CHECK (
        (state IN ('PENDING', 'RUNNING') AND completed_at IS NULL)
        OR (state IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NOT NULL)
    ),
    CONSTRAINT chk_collab_file_task_item_result CHECK (
        NOT (result_file_id IS NOT NULL AND result_directory_id IS NOT NULL)
        AND (result_revision_id IS NULL OR result_file_id IS NOT NULL)
        AND (result_object_version_id IS NULL OR result_file_id IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

DELIMITER $$
CREATE TRIGGER trg_v98_file_task_item_snapshot_immutable
BEFORE UPDATE ON data_collaboration_file_task_items
FOR EACH ROW
BEGIN
    IF NOT (OLD.project_id <=> NEW.project_id)
       OR NOT (OLD.task_id <=> NEW.task_id)
       OR NOT (OLD.ordinal <=> NEW.ordinal)
       OR NOT (BINARY OLD.resource_type <=> BINARY NEW.resource_type)
       OR NOT (OLD.source_file_id <=> NEW.source_file_id)
       OR NOT (OLD.source_directory_id <=> NEW.source_directory_id)
       OR NOT (OLD.source_revision_id <=> NEW.source_revision_id)
       OR NOT (BINARY OLD.source_checksum <=> BINARY NEW.source_checksum)
       OR NOT (OLD.source_size_bytes <=> NEW.source_size_bytes)
       OR NOT (BINARY OLD.relative_path <=> BINARY NEW.relative_path)
       OR NOT (OLD.expected_row_version <=> NEW.expected_row_version) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'file task item snapshot is immutable';
    END IF;
END$$
DELIMITER ;

CREATE TABLE data_collaboration_file_task_artifacts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    artifact_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    artifact_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_object_id BIGINT NOT NULL,
    object_version_id BIGINT NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PREPARING',
    failure_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    expires_at TIMESTAMP NOT NULL,
    cleanup_started_at TIMESTAMP NULL,
    cleaned_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_file_task_artifact_uuid (artifact_uuid),
    UNIQUE KEY uk_collab_file_task_artifact_task (project_id, task_id),
    UNIQUE KEY uk_collab_file_task_artifact_scope (project_id, task_id, id),
    KEY idx_collab_file_task_artifact_expiry (state, expires_at, id),
    CONSTRAINT fk_collab_file_task_artifact_task
        FOREIGN KEY (project_id, task_id)
        REFERENCES data_collaboration_file_tasks (project_id, id),
    CONSTRAINT fk_collab_file_task_artifact_storage
        FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT fk_collab_file_task_artifact_object_version
        FOREIGN KEY (object_version_id) REFERENCES data_file_object_versions (id),
    CONSTRAINT chk_collab_file_task_artifact_type CHECK (artifact_type IN ('ZIP')),
    CONSTRAINT chk_collab_file_task_artifact_state CHECK (
        state IN ('PREPARING', 'READY', 'CLEANUP_PENDING', 'CLEANED', 'FAILED')
    ),
    CONSTRAINT chk_collab_file_task_artifact_checksum CHECK (
        REGEXP_LIKE(checksum, '^[0-9a-f]{64}$', 'c')
    ),
    CONSTRAINT chk_collab_file_task_artifact_size CHECK (size_bytes >= 0),
    CONSTRAINT chk_collab_file_task_artifact_expiry CHECK (
        expires_at > created_at
    ),
    CONSTRAINT chk_collab_file_task_artifact_version CHECK (row_version >= 0),
    CONSTRAINT chk_collab_file_task_artifact_failure CHECK (
        (state = 'FAILED' AND failure_code IS NOT NULL)
        OR (state <> 'FAILED' AND failure_code IS NULL)
    ),
    CONSTRAINT chk_collab_file_task_artifact_cleanup CHECK (
        (state = 'CLEANED' AND cleaned_at IS NOT NULL)
        OR (state <> 'CLEANED' AND cleaned_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_collaboration_file_task_download_tickets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    artifact_id BIGINT NOT NULL,
    issued_to BIGINT NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    issued_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    consumed_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_file_task_download_ticket_digest (ticket_digest),
    KEY idx_collab_file_task_download_ticket_expiry (state, expires_at, id),
    KEY idx_collab_file_task_download_ticket_user (
        project_id, issued_to, state, expires_at
    ),
    CONSTRAINT fk_collab_file_task_download_ticket_artifact
        FOREIGN KEY (project_id, task_id, artifact_id)
        REFERENCES data_collaboration_file_task_artifacts (project_id, task_id, id),
    CONSTRAINT fk_collab_file_task_download_ticket_user
        FOREIGN KEY (issued_to) REFERENCES core_users (id),
    CONSTRAINT chk_collab_file_task_download_ticket_digest CHECK (
        REGEXP_LIKE(ticket_digest, '^[0-9a-f]{64}$', 'c')
    ),
    CONSTRAINT chk_collab_file_task_download_ticket_state CHECK (
        state IN ('ACTIVE', 'CONSUMED', 'REVOKED', 'EXPIRED')
    ),
    CONSTRAINT chk_collab_file_task_download_ticket_time CHECK (
        expires_at > issued_at
    ),
    CONSTRAINT chk_collab_file_task_download_ticket_version CHECK (row_version >= 0),
    CONSTRAINT chk_collab_file_task_download_ticket_lifecycle CHECK (
        (state = 'ACTIVE' AND consumed_at IS NULL AND revoked_at IS NULL)
        OR (state = 'CONSUMED' AND consumed_at IS NOT NULL AND revoked_at IS NULL)
        OR (state = 'REVOKED' AND revoked_at IS NOT NULL AND consumed_at IS NULL)
        OR (state = 'EXPIRED' AND consumed_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_project_change_retention_watermarks (
    project_id BIGINT PRIMARY KEY,
    purged_through_event_id BIGINT NOT NULL DEFAULT 0,
    retention_days SMALLINT NOT NULL DEFAULT 7,
    retained_since TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_project_change_retention_time (retained_since),
    CONSTRAINT fk_project_change_retention_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_project_change_retention_event CHECK (purged_through_event_id >= 0),
    CONSTRAINT chk_project_change_retention_days CHECK (retention_days >= 7),
    CONSTRAINT chk_project_change_retention_version CHECK (row_version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
