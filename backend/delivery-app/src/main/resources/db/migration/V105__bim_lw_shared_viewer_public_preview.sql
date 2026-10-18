-- Fixed-version BIM-LW Viewer sharing. Tokens remain one-way digests and all
-- physical storage coordinates stay behind the existing artifact store.

CREATE TABLE visualization_bim_lw_preview_shares (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_handle CHAR(72) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    artifact_set_id BIGINT NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    readiness_level VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'INTERACTIVE_READY',
    version_label VARCHAR(128) NOT NULL,
    model_name VARCHAR(512) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_by BIGINT NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    revoked_by BIGINT NULL,
    revoke_reason VARCHAR(128) NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    active_target_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (
            CASE WHEN status = 'ACTIVE' THEN SHA2(CONCAT_WS(':',
                project_id, model_id, revision_id), 256) ELSE NULL END
        ) STORED,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_preview_share_handle (share_handle),
    UNIQUE KEY uk_bim_lw_preview_share_token (share_token_hash),
    UNIQUE KEY uk_bim_lw_preview_share_active_target (active_target_key),
    KEY idx_bim_lw_preview_share_project (project_id, model_id, revision_id, status),
    KEY idx_bim_lw_preview_share_expiry (status, expires_at),
    CONSTRAINT fk_bim_lw_preview_share_model
        FOREIGN KEY (project_id, model_id, file_id)
        REFERENCES data_model_integrations (project_id, id, model_file_id),
    CONSTRAINT fk_bim_lw_preview_share_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_bim_lw_preview_share_source
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_bim_lw_preview_share_artifact
        FOREIGN KEY (artifact_set_id) REFERENCES visualization_bim_lw_artifact_sets (id),
    CONSTRAINT fk_bim_lw_preview_share_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_bim_lw_preview_share_revoker
        FOREIGN KEY (revoked_by) REFERENCES core_users (id),
    CONSTRAINT chk_bim_lw_preview_share_handle
        CHECK (share_handle REGEXP '^bmshare_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_preview_share_token_hash
        CHECK (share_token_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_preview_share_artifact_digest
        CHECK (artifact_set_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_preview_share_readiness
        CHECK (readiness_level = 'INTERACTIVE_READY'),
    CONSTRAINT chk_bim_lw_preview_share_status
        CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED', 'SOURCE_INVALID')),
    CONSTRAINT chk_bim_lw_preview_share_revocation CHECK (
        (status = 'REVOKED' AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
        OR (status <> 'REVOKED' AND revoked_at IS NULL AND revoked_by IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_public_viewer_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_id BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    last_accessed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_public_session_token (session_token_hash),
    KEY idx_bim_lw_public_session_share (share_id, status, expires_at),
    CONSTRAINT fk_bim_lw_public_session_share
        FOREIGN KEY (share_id) REFERENCES visualization_bim_lw_preview_shares (id),
    CONSTRAINT chk_bim_lw_public_session_token_hash
        CHECK (session_token_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_public_session_status
        CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE visualization_bim_lw_component_projection_rows
    ADD COLUMN component_ref CHAR(71) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (
            CONCAT('bimcmp_', SHA2(CONCAT(artifact_set_id, ':', component_local_id), 256))
        ) STORED,
    ADD COLUMN parent_component_local_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN component_discipline VARCHAR(255) NULL,
    ADD COLUMN component_external_id VARCHAR(255) NULL,
    ADD COLUMN bounds_min_x DOUBLE NULL,
    ADD COLUMN bounds_min_y DOUBLE NULL,
    ADD COLUMN bounds_min_z DOUBLE NULL,
    ADD COLUMN bounds_max_x DOUBLE NULL,
    ADD COLUMN bounds_max_y DOUBLE NULL,
    ADD COLUMN bounds_max_z DOUBLE NULL,
    ADD KEY idx_bim_lw_projection_parent (
        artifact_set_id, parent_component_local_id, id
    ),
    ADD UNIQUE KEY uk_bim_lw_projection_component_ref (component_ref),
    ADD CONSTRAINT chk_bim_lw_projection_bounds CHECK (
        (bounds_min_x IS NULL AND bounds_min_y IS NULL AND bounds_min_z IS NULL
         AND bounds_max_x IS NULL AND bounds_max_y IS NULL AND bounds_max_z IS NULL)
        OR
        (bounds_min_x IS NOT NULL AND bounds_min_y IS NOT NULL AND bounds_min_z IS NOT NULL
         AND bounds_max_x IS NOT NULL AND bounds_max_y IS NOT NULL AND bounds_max_z IS NOT NULL
         AND bounds_min_x <= bounds_max_x
         AND bounds_min_y <= bounds_max_y
         AND bounds_min_z <= bounds_max_z)
    );
