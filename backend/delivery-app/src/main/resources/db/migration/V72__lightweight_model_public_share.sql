-- Controlled public sharing for exact immutable lightweight model outputs.
-- The ledger stores only opaque identities and hashes. Physical storage
-- locations remain owned by data_storage_objects and are never copied here.

INSERT INTO core_permissions (code, name, module_code)
SELECT 'VISUALIZATION_LIGHTWEIGHT_SHARE', '分享轻量化模型', 'visualization'
WHERE NOT EXISTS (
    SELECT 1 FROM core_permissions
    WHERE code = 'VISUALIZATION_LIGHTWEIGHT_SHARE' AND deleted = 0
);

UPDATE core_permissions
SET name = '分享轻量化模型', module_code = 'visualization', deleted = 0
WHERE code = 'VISUALIZATION_LIGHTWEIGHT_SHARE';

INSERT INTO core_role_permissions (role_id, permission_id, data_scope, deleted)
SELECT role.id, permission.id, 'PROJECT', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.code = 'VISUALIZATION_LIGHTWEIGHT_SHARE'
 AND permission.deleted = 0
WHERE role.code IN ('PROJECT_OWNER', 'BIM_LEAD', 'PROJECT_ADMIN')
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;

CREATE TABLE visualization_model_shares (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    public_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    secret_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NULL,
    source_object_version_id BIGINT NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_id BIGINT NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(512) NOT NULL,
    version_label VARCHAR(128) NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_by BIGINT NOT NULL,
    creator_auth_version BIGINT NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    revoked_by BIGINT NULL,
    revoke_reason VARCHAR(128) NULL,
    access_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    last_accessed_at TIMESTAMP NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    active_target_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (
            CASE WHEN status = 'ACTIVE' THEN target_fingerprint ELSE NULL END
        ) STORED,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_share_uuid (share_uuid),
    UNIQUE KEY uk_model_share_public_id (public_id),
    UNIQUE KEY uk_model_share_active_target (active_target_fingerprint),
    KEY idx_model_share_project_file (project_id, file_id, status),
    KEY idx_model_share_expiry (status, expires_at),
    KEY idx_model_share_creator (created_by, status),
    CONSTRAINT fk_model_share_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_model_share_file
        FOREIGN KEY (project_id, file_id) REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_model_share_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_model_share_source_object
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_model_share_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_model_share_revoker
        FOREIGN KEY (revoked_by) REFERENCES core_users (id),
    CONSTRAINT chk_model_share_secret_hash
        CHECK (secret_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_model_share_source_checksum
        CHECK (source_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_model_share_target_fingerprint
        CHECK (target_fingerprint REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_model_share_target_type
        CHECK (target_type IN ('NATIVE_ARTIFACT', 'GLANDAR_JOB', 'BIM_LW_ARTIFACT_SET')),
    CONSTRAINT chk_model_share_provider
        CHECK (provider IN ('NATIVE_GLTF', 'BLENDER', 'GLANDAR_LEGACY', 'OPEN_IFC', 'REVIT_BRIDGE')),
    CONSTRAINT chk_model_share_status
        CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED')),
    CONSTRAINT chk_model_share_auth_version CHECK (creator_auth_version > 0),
    CONSTRAINT chk_model_share_revocation CHECK (
        (status = 'REVOKED' AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
        OR (status <> 'REVOKED' AND revoked_at IS NULL AND revoked_by IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_model_share_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_id BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    access_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    last_accessed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_share_session_hash (session_hash),
    KEY idx_model_share_session_share (share_id, status, expires_at),
    KEY idx_model_share_session_expiry (status, expires_at),
    CONSTRAINT fk_model_share_session_share
        FOREIGN KEY (share_id) REFERENCES visualization_model_shares (id),
    CONSTRAINT chk_model_share_session_hash
        CHECK (session_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_model_share_session_status
        CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
