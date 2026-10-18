-- Browser-resumable file upload ledger.
-- This is upload-process state only. Authoritative file, revision, and object
-- identities remain data_file_resources, data_file_revisions,
-- data_file_object_versions, and data_storage_objects.

CREATE TABLE data_file_upload_sessions (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PREPARED',
    expected_entry_count INT NOT NULL,
    declared_total_size_bytes BIGINT NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    paused_at TIMESTAMP NULL,
    cancelled_at TIMESTAMP NULL,
    expired_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_upload_session_idempotency (project_id, user_id, idempotency_key),
    KEY idx_file_upload_session_expiry (status, expires_at),
    KEY idx_file_upload_session_project_user (project_id, user_id, status),
    CONSTRAINT fk_file_upload_session_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_file_upload_session_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_file_upload_session_status
        CHECK (status IN ('PREPARED', 'UPLOADING', 'PAUSED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT chk_file_upload_session_entry_count CHECK (expected_entry_count > 0),
    CONSTRAINT chk_file_upload_session_declared_size CHECK (declared_total_size_bytes > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_upload_entries (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    entry_ordinal INT NOT NULL,
    target_directory_id BIGINT NOT NULL,
    requested_relative_path VARCHAR(1024) NULL,
    original_name VARCHAR(255) NOT NULL,
    declared_content_type VARCHAR(255) NULL,
    declared_size_bytes BIGINT NOT NULL,
    declared_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    chunk_size_bytes BIGINT NOT NULL,
    part_count INT NOT NULL,
    conflict_action VARCHAR(16) NULL,
    state VARCHAR(32) NOT NULL DEFAULT 'PREPARED',
    staging_storage_object_id BIGINT NULL,
    target_file_id BIGINT NULL,
    target_revision_id BIGINT NULL,
    target_object_version_id BIGINT NULL,
    failure_code VARCHAR(64) NULL,
    failure_message VARCHAR(1000) NULL,
    completed_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_upload_entry_ordinal (session_id, entry_ordinal),
    KEY idx_file_upload_entry_state (session_id, state, entry_ordinal),
    KEY idx_file_upload_entry_target_directory (target_directory_id, state),
    KEY idx_file_upload_entry_target_file (target_file_id, target_revision_id),
    CONSTRAINT fk_file_upload_entry_session
        FOREIGN KEY (session_id) REFERENCES data_file_upload_sessions (id),
    CONSTRAINT fk_file_upload_entry_directory
        FOREIGN KEY (target_directory_id) REFERENCES data_nas_directory_records (id),
    CONSTRAINT fk_file_upload_entry_staging_object
        FOREIGN KEY (staging_storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT fk_file_upload_entry_target_file
        FOREIGN KEY (target_file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_file_upload_entry_target_revision
        FOREIGN KEY (target_revision_id) REFERENCES data_file_revisions (id),
    CONSTRAINT fk_file_upload_entry_target_object_version
        FOREIGN KEY (target_object_version_id) REFERENCES data_file_object_versions (id),
    CONSTRAINT chk_file_upload_entry_ordinal CHECK (entry_ordinal > 0),
    CONSTRAINT chk_file_upload_entry_size CHECK (declared_size_bytes > 0),
    CONSTRAINT chk_file_upload_entry_chunk_size CHECK (chunk_size_bytes > 0),
    CONSTRAINT chk_file_upload_entry_part_count CHECK (part_count > 0),
    CONSTRAINT chk_file_upload_entry_conflict_action
        CHECK (conflict_action IS NULL OR conflict_action IN ('OVERWRITE', 'SKIP')),
    CONSTRAINT chk_file_upload_entry_state
        CHECK (state IN ('PREPARED', 'WAITING_FOR_CONFLICT', 'UPLOADING', 'RETRYING',
            'VERIFYING', 'SCANNING', 'COMMITTING', 'AVAILABLE', 'SKIPPED', 'FAILED',
            'CANCELLED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_upload_parts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    entry_id BIGINT NOT NULL,
    part_number INT NOT NULL,
    size_bytes BIGINT NOT NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_object_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'STORED',
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_upload_part_number (entry_id, part_number),
    UNIQUE KEY uk_file_upload_part_storage_object (storage_object_id),
    KEY idx_file_upload_part_entry_status (entry_id, status, part_number),
    CONSTRAINT fk_file_upload_part_entry
        FOREIGN KEY (entry_id) REFERENCES data_file_upload_entries (id),
    CONSTRAINT fk_file_upload_part_storage_object
        FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_file_upload_part_number CHECK (part_number > 0),
    CONSTRAINT chk_file_upload_part_size CHECK (size_bytes > 0),
    CONSTRAINT chk_file_upload_part_status
        CHECK (status IN ('STORED', 'REPLACED', 'CLEANUP_PENDING', 'CLEANED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_upload_cleanup_tasks (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    entry_id BIGINT NULL,
    storage_object_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NULL,
    lease_owner VARCHAR(128) NULL,
    lease_until TIMESTAMP NULL,
    last_error_code VARCHAR(64) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    completed_at TIMESTAMP NULL,
    UNIQUE KEY uk_file_upload_cleanup_storage_object (storage_object_id),
    KEY idx_file_upload_cleanup_due (status, next_attempt_at, lease_until),
    KEY idx_file_upload_cleanup_session (session_id, entry_id),
    CONSTRAINT fk_file_upload_cleanup_session
        FOREIGN KEY (session_id) REFERENCES data_file_upload_sessions (id),
    CONSTRAINT fk_file_upload_cleanup_entry
        FOREIGN KEY (entry_id) REFERENCES data_file_upload_entries (id),
    CONSTRAINT fk_file_upload_cleanup_storage_object
        FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_file_upload_cleanup_status
        CHECK (status IN ('PENDING', 'CLAIMED', 'RETRYING', 'CLEANED', 'FAILED')),
    CONSTRAINT chk_file_upload_cleanup_attempt_count CHECK (attempt_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
