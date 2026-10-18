-- Main-owned BIM-LW V2 Viewer launch and session fence.

ALTER TABLE visualization_bim_lw_artifact_sets
    ADD UNIQUE KEY uk_bim_lw_artifact_viewer_scope (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, id, artifact_set_digest
    );

CREATE TABLE visualization_bim_lw_viewer_launches (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    launch_code_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    account_auth_version BIGINT UNSIGNED NOT NULL,
    surface VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BIM_VIEW',
    artifact_set_id BIGINT NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pointer_epoch BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    consumed_at TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_lw_viewer_launch_hash (launch_code_hash),
    UNIQUE KEY uk_bim_lw_viewer_launch_scope (
        id, user_id, account_auth_version, surface,
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest, pointer_epoch
    ),
    KEY idx_bim_lw_viewer_launch_expiry (status, expires_at, id),
    CONSTRAINT fk_bim_lw_viewer_launch_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_bim_lw_viewer_launch_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_bim_lw_viewer_launch_artifact FOREIGN KEY (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest
    ) REFERENCES visualization_bim_lw_artifact_sets (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, id,
        artifact_set_digest
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_hash CHECK (
        launch_code_hash REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_digest CHECK (
        artifact_set_digest REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_surface CHECK (
        surface IN ('DATAHUB', 'COLLAB', 'MOBILE')
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_status CHECK (
        status IN ('ACTIVE', 'CONSUMED', 'EXPIRED', 'REVOKED')
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_consumed CHECK (
        (status = 'CONSUMED' AND consumed_at IS NOT NULL)
        OR (status <> 'CONSUMED' AND consumed_at IS NULL)
    ),
    CONSTRAINT chk_bim_lw_viewer_launch_epoch CHECK (pointer_epoch > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_viewer_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    launch_id BIGINT NOT NULL,
    session_handle_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    account_auth_version BIGINT UNSIGNED NOT NULL,
    surface VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BIM_VIEW',
    artifact_set_id BIGINT NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pointer_epoch BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    revoked_at TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_lw_viewer_session_launch (launch_id),
    UNIQUE KEY uk_bim_lw_viewer_session_handle (session_handle_hash),
    UNIQUE KEY uk_bim_lw_viewer_session_scope (
        id, user_id, account_auth_version, surface,
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest, pointer_epoch
    ),
    KEY idx_bim_lw_viewer_session_user (user_id, status, expires_at, id),
    KEY idx_bim_lw_viewer_session_scope_read (
        project_id, model_id, revision_id, status, expires_at, id
    ),
    CONSTRAINT fk_bim_lw_viewer_session_launch FOREIGN KEY (
        launch_id, user_id, account_auth_version, surface,
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest, pointer_epoch
    ) REFERENCES visualization_bim_lw_viewer_launches (
        id, user_id, account_auth_version, surface,
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest, pointer_epoch
    ),
    CONSTRAINT fk_bim_lw_viewer_session_artifact FOREIGN KEY (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, artifact_set_id,
        artifact_set_digest
    ) REFERENCES visualization_bim_lw_artifact_sets (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, id,
        artifact_set_digest
    ),
    CONSTRAINT chk_bim_lw_viewer_session_handle CHECK (
        session_handle_hash REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_lw_viewer_session_digest CHECK (
        artifact_set_digest REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_lw_viewer_session_surface CHECK (
        surface IN ('DATAHUB', 'COLLAB', 'MOBILE')
    ),
    CONSTRAINT chk_bim_lw_viewer_session_status CHECK (
        status IN ('ACTIVE', 'EXPIRED', 'REVOKED')
    ),
    CONSTRAINT chk_bim_lw_viewer_session_revoked CHECK (
        (status = 'REVOKED' AND revoked_at IS NOT NULL)
        OR (status <> 'REVOKED' AND revoked_at IS NULL)
    ),
    CONSTRAINT chk_bim_lw_viewer_session_epoch CHECK (pointer_epoch > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE visualization_bim_worker_attempt_bindings
    ADD UNIQUE KEY uk_bim_worker_binding_maintenance_scope (
        id, job_id, attempt_id, project_id
    );

CREATE TABLE visualization_bim_worker_binding_maintenance_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    expected_row_version BIGINT UNSIGNED NOT NULL,
    from_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    to_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(191) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_binding_maintenance_idempotency (idempotency_key),
    KEY idx_bim_worker_binding_maintenance_binding (binding_id, occurred_at, id),
    CONSTRAINT fk_bim_worker_binding_maintenance_binding FOREIGN KEY (
        binding_id, job_id, attempt_id, project_id
    ) REFERENCES visualization_bim_worker_attempt_bindings (
        id, job_id, attempt_id, project_id
    ),
    CONSTRAINT chk_bim_worker_binding_maintenance_states CHECK (
        from_state = 'ACTIVE' AND to_state = 'REVOKED'
    ),
    CONSTRAINT chk_bim_worker_binding_maintenance_reason CHECK (
        reason_code REGEXP '^[A-Z0-9_]{1,96}$'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
