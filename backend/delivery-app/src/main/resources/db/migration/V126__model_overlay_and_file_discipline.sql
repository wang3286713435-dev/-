-- Expand-only migration for multi-discipline IFC overlay, manual alignment,
-- visitor/team shared viewpoints on overlays, and file discipline/storey classification.

ALTER TABLE data_file_resources
    ADD COLUMN storey_label VARCHAR(128) NULL;

ALTER TABLE data_file_resources
    ADD KEY idx_data_file_project_storey (project_id, storey_label),
    ALGORITHM=INPLACE,
    LOCK=NONE;

ALTER TABLE data_nas_directory_records
    ADD COLUMN default_discipline VARCHAR(64) NULL;

CREATE TABLE visualization_model_overlays (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    overlay_handle VARCHAR(72) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    name VARCHAR(256) NOT NULL,
    storey_label VARCHAR(128) NULL,
    workspace_mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'TEMPORARY',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    share_handle VARCHAR(72) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_token_encrypted VARCHAR(512) NULL,
    viewer_url VARCHAR(512) NULL,
    expiry_days INT NOT NULL DEFAULT 14,
    generate_qr TINYINT(1) NOT NULL DEFAULT 1,
    expires_at TIMESTAMP NOT NULL,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_overlay_handle (overlay_handle),
    UNIQUE KEY uk_model_overlay_share_handle (share_handle),
    UNIQUE KEY uk_model_overlay_share_token (share_token_hash),
    KEY idx_model_overlay_project_status (project_id, status, updated_at),
    CONSTRAINT fk_model_overlay_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_model_overlay_workspace_mode
        CHECK (workspace_mode IN ('TEMPORARY', 'FORMAL')),
    CONSTRAINT chk_model_overlay_status
        CHECK (status IN ('ACTIVE', 'EXPIRED', 'REVOKED', 'ARCHIVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_model_overlay_members (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    overlay_id BIGINT NOT NULL,
    member_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    artifact_set_id BIGINT NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(256) NOT NULL,
    discipline_code VARCHAR(64) NULL,
    discipline_name VARCHAR(128) NOT NULL DEFAULT '项目模型',
    file_name VARCHAR(512) NOT NULL,
    is_reference TINYINT(1) NOT NULL DEFAULT 0,
    visible_default TINYINT(1) NOT NULL DEFAULT 1,
    sort_order INT NOT NULL DEFAULT 0,
    alignment_mode VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'AUTO_SHARED_COORDS',
    auto_transform_json TEXT NULL,
    manual_transform_json TEXT NULL,
    diagnostic_json TEXT NULL,
    updated_by_label VARCHAR(128) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_overlay_member_key (overlay_id, member_key),
    KEY idx_model_overlay_member_sort (overlay_id, sort_order),
    CONSTRAINT fk_model_overlay_member_overlay
        FOREIGN KEY (overlay_id) REFERENCES visualization_model_overlays (id) ON DELETE CASCADE,
    CONSTRAINT chk_model_overlay_alignment_mode
        CHECK (alignment_mode IN (
            'AUTO_SHARED_COORDS',
            'AUTO_BUILDING_FRAME',
            'NEEDS_MANUAL_ALIGNMENT',
            'MANUAL_ALIGNED'
        ))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_model_overlay_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    overlay_id BIGINT NOT NULL,
    session_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_overlay_session_token (session_token_hash),
    KEY idx_model_overlay_session_expiry (expires_at),
    CONSTRAINT fk_model_overlay_session_overlay
        FOREIGN KEY (overlay_id) REFERENCES visualization_model_overlays (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_model_overlay_viewpoints (
    id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    overlay_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    binding_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'viewpoint',
    name VARCHAR(256) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    created_by_username VARCHAR(64) NOT NULL,
    created_by_display_name VARCHAR(128) NOT NULL,
    updated_by_username VARCHAR(64) NOT NULL,
    binding_json TEXT NOT NULL,
    payload_json MEDIUMTEXT NOT NULL,
    idempotency_key VARCHAR(128) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at TIMESTAMP NULL,
    UNIQUE KEY uk_overlay_viewpoint_idempotency (overlay_id, created_by_username, idempotency_key),
    KEY idx_overlay_viewpoint_list (overlay_id, binding_digest, deleted_at, created_at),
    CONSTRAINT fk_overlay_viewpoint_overlay
        FOREIGN KEY (overlay_id) REFERENCES visualization_model_overlays (id) ON DELETE CASCADE,
    CONSTRAINT chk_overlay_viewpoint_id
        CHECK (id REGEXP '^[0-9a-f]{32}$'),
    CONSTRAINT chk_overlay_viewpoint_digest
        CHECK (binding_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_overlay_viewpoint_kind
        CHECK (kind = 'viewpoint')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
