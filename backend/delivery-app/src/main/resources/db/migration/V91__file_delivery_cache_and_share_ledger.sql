-- Unified high-speed delivery cache and secure single-file sharing ledger.
-- Company MinIO and the canonical file/revision/object ledgers remain authoritative.
-- Tencent COS is a private, disposable cache and provider locations never leave the backend.

ALTER TABLE data_file_revision_objects
    ADD UNIQUE KEY uk_revision_object_scope_id (project_id, file_id, revision_id, id);

CREATE TABLE data_file_delivery_cache_control (
    id TINYINT PRIMARY KEY,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT chk_file_delivery_cache_control_singleton CHECK (id = 1),
    CONSTRAINT chk_file_delivery_cache_control_version CHECK (row_version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO data_file_delivery_cache_control (id) VALUES (1);

CREATE TABLE data_file_delivery_cache_entries (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    cache_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_revision_object_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_size_bytes BIGINT NOT NULL,
    source_mime_type VARCHAR(255) NULL,
    requested_by BIGINT NOT NULL,
    cache_provider VARCHAR(32) NOT NULL DEFAULT 'TENCENT_COS',
    provider_object_ref VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NULL,
    state VARCHAR(24) NOT NULL DEFAULT 'NOT_CACHED',
    uploaded_bytes BIGINT NOT NULL DEFAULT 0,
    last_progress_at TIMESTAMP NULL,
    failure_code VARCHAR(64) NULL,
    successful_get_count BIGINT NOT NULL DEFAULT 0,
    successful_get_bytes BIGINT NOT NULL DEFAULT 0,
    last_successful_get_at TIMESTAMP NULL,
    heat_score DECIMAL(20, 6) NOT NULL DEFAULT 0,
    active_reference_count INT NOT NULL DEFAULT 0,
    protected_until TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_delivery_cache_uuid (cache_uuid),
    UNIQUE KEY uk_file_delivery_cache_source (project_id, file_id, revision_id, source_checksum),
    UNIQUE KEY uk_file_delivery_cache_scope (
        id, project_id, file_id, revision_id, source_checksum
    ),
    KEY idx_file_delivery_cache_state (state, deleted, updated_at),
    KEY idx_file_delivery_cache_evict (state, active_reference_count, protected_until, heat_score),
    KEY idx_file_delivery_cache_object_version (file_id, source_object_version_id),
    CONSTRAINT fk_file_delivery_cache_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_file_delivery_cache_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_file_delivery_cache_revision_object
        FOREIGN KEY (project_id, file_id, revision_id, source_revision_object_id)
        REFERENCES data_file_revision_objects (project_id, file_id, revision_id, id),
    CONSTRAINT fk_file_delivery_cache_object_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_delivery_cache_requester
        FOREIGN KEY (requested_by) REFERENCES core_users (id),
    CONSTRAINT chk_file_delivery_cache_checksum
        CHECK (source_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_file_delivery_cache_size CHECK (source_size_bytes > 0),
    CONSTRAINT chk_file_delivery_cache_uploaded
        CHECK (uploaded_bytes >= 0 AND uploaded_bytes <= source_size_bytes),
    CONSTRAINT chk_file_delivery_cache_heat CHECK (heat_score >= 0),
    CONSTRAINT chk_file_delivery_cache_counts
        CHECK (successful_get_count >= 0 AND successful_get_bytes >= 0
            AND active_reference_count >= 0),
    CONSTRAINT chk_file_delivery_cache_state CHECK (
        state IN ('NOT_CACHED', 'QUEUED', 'UPLOADING', 'VERIFYING',
                  'READY', 'EVICTABLE', 'EVICTING', 'DELETED', 'FAILED')
    ),
    CONSTRAINT chk_file_delivery_cache_provider CHECK (cache_provider = 'TENCENT_COS'),
    CONSTRAINT chk_file_delivery_cache_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_delivery_cache_attempts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    cache_entry_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    state VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    provider_upload_id VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL,
    uploaded_bytes BIGINT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until TIMESTAMP NULL,
    lease_epoch BIGINT NOT NULL DEFAULT 0,
    fencing_token CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NULL,
    failure_code VARCHAR(64) NULL,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    active_cache_entry_id BIGINT GENERATED ALWAYS AS (
        CASE
            WHEN state IN ('PENDING', 'UPLOADING', 'VERIFYING', 'RETRYING')
             AND deleted = 0 THEN cache_entry_id
            ELSE NULL
        END
    ) STORED,
    UNIQUE KEY uk_file_delivery_attempt_number (cache_entry_id, attempt_no),
    UNIQUE KEY uk_file_delivery_attempt_active (active_cache_entry_id),
    KEY idx_file_delivery_attempt_claim (state, lease_until, created_at),
    CONSTRAINT fk_file_delivery_attempt_cache
        FOREIGN KEY (cache_entry_id) REFERENCES data_file_delivery_cache_entries (id),
    CONSTRAINT chk_file_delivery_attempt_number CHECK (attempt_no > 0),
    CONSTRAINT chk_file_delivery_attempt_bytes CHECK (uploaded_bytes >= 0),
    CONSTRAINT chk_file_delivery_attempt_lease_epoch CHECK (lease_epoch >= 0),
    CONSTRAINT chk_file_delivery_attempt_retry_count CHECK (retry_count >= 0),
    CONSTRAINT chk_file_delivery_attempt_fencing_token CHECK (
        fencing_token IS NULL OR fencing_token REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_file_delivery_attempt_state CHECK (
        state IN ('PENDING', 'UPLOADING', 'VERIFYING', 'RETRYING',
                  'SUCCEEDED', 'FAILED', 'ABORTED')
    ),
    CONSTRAINT chk_file_delivery_attempt_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_delivery_cache_parts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    attempt_id BIGINT NOT NULL,
    part_number INT NOT NULL,
    source_offset BIGINT NOT NULL,
    size_bytes BIGINT NOT NULL,
    provider_etag VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'UPLOADED',
    uploaded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_delivery_part_number (attempt_id, part_number),
    KEY idx_file_delivery_part_state (attempt_id, state, part_number),
    CONSTRAINT fk_file_delivery_part_attempt
        FOREIGN KEY (attempt_id) REFERENCES data_file_delivery_cache_attempts (id),
    CONSTRAINT chk_file_delivery_part_number CHECK (part_number > 0),
    CONSTRAINT chk_file_delivery_part_offset CHECK (source_offset >= 0),
    CONSTRAINT chk_file_delivery_part_size CHECK (size_bytes > 0),
    CONSTRAINT chk_file_delivery_part_state
        CHECK (state IN ('UPLOADED', 'VERIFIED', 'DISCARDED')),
    CONSTRAINT chk_file_delivery_part_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_share_grants (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    public_token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    extract_code_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cache_entry_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    opaque_file_id VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    opaque_revision_id VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_by BIGINT NOT NULL,
    source_client VARCHAR(24) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL,
    mime_type VARCHAR(255) NULL,
    expires_at TIMESTAMP NOT NULL,
    max_downloads INT NOT NULL,
    used_downloads INT NOT NULL DEFAULT 0,
    state VARCHAR(24) NOT NULL DEFAULT 'PENDING_CACHE',
    revoked_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_share_uuid (share_uuid),
    UNIQUE KEY uk_file_share_public_digest (public_token_digest),
    KEY idx_file_share_owner (created_by, state, expires_at),
    KEY idx_file_share_scope (project_id, file_id, revision_id, state),
    CONSTRAINT fk_file_share_cache_scope
        FOREIGN KEY (cache_entry_id, project_id, file_id, revision_id, source_checksum)
        REFERENCES data_file_delivery_cache_entries (
            id, project_id, file_id, revision_id, source_checksum
        ),
    CONSTRAINT fk_file_share_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_file_share_checksum
        CHECK (source_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_file_share_size CHECK (size_bytes > 0),
    CONSTRAINT chk_file_share_downloads
        CHECK (used_downloads >= 0 AND used_downloads <= max_downloads),
    CONSTRAINT chk_file_share_max_downloads CHECK (max_downloads > 0),
    CONSTRAINT chk_file_share_state CHECK (
        state IN ('PENDING_CACHE', 'ACTIVE', 'REVOKED', 'EXPIRED',
                  'EXHAUSTED', 'SOURCE_INVALID')
    ),
    CONSTRAINT chk_file_share_source_client
        CHECK (source_client IN ('DATAHUB', 'COLLABORATION', 'MOBILE')),
    CONSTRAINT chk_file_share_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_share_code_attempts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_grant_id BIGINT NOT NULL,
    recipient_fingerprint_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    failed_attempts INT NOT NULL DEFAULT 0,
    blocked_until TIMESTAMP NULL,
    last_failed_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_share_code_risk (
        share_grant_id, recipient_fingerprint_digest, deleted
    ),
    KEY idx_file_share_code_blocked (blocked_until, failed_attempts),
    CONSTRAINT fk_file_share_code_grant
        FOREIGN KEY (share_grant_id) REFERENCES data_file_share_grants (id),
    CONSTRAINT chk_file_share_code_failures CHECK (failed_attempts >= 0),
    CONSTRAINT chk_file_share_code_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_share_access_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_grant_id BIGINT NOT NULL,
    session_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient_fingerprint_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    failed_code_attempts INT NOT NULL DEFAULT 0,
    blocked_until TIMESTAMP NULL,
    expires_at TIMESTAMP NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'VERIFIED',
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_share_access_session_digest (session_digest),
    KEY idx_file_share_access_grant (share_grant_id, state, expires_at),
    KEY idx_file_share_access_risk (recipient_fingerprint_digest, blocked_until),
    CONSTRAINT fk_file_share_access_grant
        FOREIGN KEY (share_grant_id) REFERENCES data_file_share_grants (id),
    CONSTRAINT chk_file_share_access_failures CHECK (failed_code_attempts >= 0),
    CONSTRAINT chk_file_share_access_state
        CHECK (state IN ('VERIFIED', 'BLOCKED', 'EXPIRED', 'REVOKED')),
    CONSTRAINT chk_file_share_access_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_share_download_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_grant_id BIGINT NOT NULL,
    access_session_id BIGINT NOT NULL,
    download_session_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    count_key_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    counted_download TINYINT NOT NULL DEFAULT 0,
    counted_at TIMESTAMP NULL,
    successful_bytes BIGINT NOT NULL DEFAULT 0,
    last_successful_range_at TIMESTAMP NULL,
    expires_at TIMESTAMP NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_share_download_session_digest (download_session_digest),
    UNIQUE KEY uk_file_share_download_count_key (count_key_digest),
    KEY idx_file_share_download_grant (share_grant_id, state, expires_at),
    CONSTRAINT fk_file_share_download_grant
        FOREIGN KEY (share_grant_id) REFERENCES data_file_share_grants (id),
    CONSTRAINT fk_file_share_download_access
        FOREIGN KEY (access_session_id) REFERENCES data_file_share_access_sessions (id),
    CONSTRAINT chk_file_share_download_counted CHECK (counted_download IN (0, 1)),
    CONSTRAINT chk_file_share_download_bytes CHECK (successful_bytes >= 0),
    CONSTRAINT chk_file_share_download_state
        CHECK (state IN ('ACTIVE', 'COMPLETED', 'EXPIRED', 'REVOKED')),
    CONSTRAINT chk_file_share_download_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_delivery_usage_daily (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    usage_date DATE NOT NULL,
    cache_provider VARCHAR(32) NOT NULL DEFAULT 'TENCENT_COS',
    successful_get_count BIGINT NOT NULL DEFAULT 0,
    successful_get_bytes BIGINT NOT NULL DEFAULT 0,
    distinct_cache_entries BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_delivery_usage_day (usage_date, cache_provider),
    CONSTRAINT chk_file_delivery_usage_counts
        CHECK (successful_get_count >= 0 AND successful_get_bytes >= 0
            AND distinct_cache_entries >= 0),
    CONSTRAINT chk_file_delivery_usage_provider CHECK (cache_provider = 'TENCENT_COS'),
    CONSTRAINT chk_file_delivery_usage_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
