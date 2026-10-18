-- COLLAB-BIM-V1A expand phase.
-- Only additive, nullable structures are introduced here. Existing model files are
-- not promoted to business revisions unless V57 can prove an unambiguous object.

ALTER TABLE data_file_resources
    ADD UNIQUE KEY uk_data_file_project_id (project_id, id);

ALTER TABLE masterdata_section_nodes
    ADD UNIQUE KEY uk_section_project_id (project_id, id);

ALTER TABLE data_model_integrations
    ADD UNIQUE KEY uk_data_model_project_id (project_id, id);

ALTER TABLE data_file_object_versions
    ADD UNIQUE KEY uk_file_object_file_id (file_id, id);

ALTER TABLE collab_workspace_sessions
    ADD UNIQUE KEY uk_collab_workspace_project_id (project_id, id),
    ADD UNIQUE KEY uk_collab_workspace_principal (
        project_id, id, member_id, user_id, member_auth_version
    );

ALTER TABLE collab_project_members
    ADD UNIQUE KEY uk_collab_member_principal (project_id, id, user_id);

CREATE TABLE data_file_revisions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_no INT NOT NULL,
    version_label VARCHAR(32) NOT NULL,
    supersedes_revision_id BIGINT NULL,
    source_upload_session_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(128) NULL,
    size_bytes BIGINT NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    remark VARCHAR(1000) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PROCESSING',
    failure_code VARCHAR(64) NULL,
    failure_message VARCHAR(1000) NULL,
    uploaded_by BIGINT NULL,
    uploaded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_revision_no (project_id, file_id, revision_no),
    UNIQUE KEY uk_file_revision_source_session (source_upload_session_id),
    UNIQUE KEY uk_file_revision_project_id (project_id, id),
    UNIQUE KEY uk_file_revision_project_file_id (project_id, file_id, id),
    KEY idx_file_revision_status (project_id, status, uploaded_at),
    CONSTRAINT fk_file_revision_project_file
        FOREIGN KEY (project_id, file_id) REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_file_revision_uploader FOREIGN KEY (uploaded_by) REFERENCES core_users (id),
    CONSTRAINT chk_file_revision_no CHECK (revision_no > 0),
    CONSTRAINT chk_file_revision_status CHECK (status IN ('PROCESSING', 'READY', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_revision_notes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    note_text VARCHAR(2000) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_revision_note_revision_time (project_id, revision_id, created_at),
    CONSTRAINT fk_revision_note_revision
        FOREIGN KEY (project_id, revision_id) REFERENCES data_file_revisions (project_id, id),
    CONSTRAINT fk_revision_note_creator FOREIGN KEY (created_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_revision_objects (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    object_version_id BIGINT NOT NULL,
    binding_type VARCHAR(32) NOT NULL DEFAULT 'UPLOAD_SOURCE',
    current_read TINYINT NOT NULL DEFAULT 0,
    bound_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    retired_at TIMESTAMP NULL,
    current_revision_slot BIGINT
        GENERATED ALWAYS AS (
            CASE WHEN current_read = 1 AND retired_at IS NULL THEN revision_id ELSE NULL END
        ) STORED,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_revision_object_version (object_version_id),
    UNIQUE KEY uk_revision_current_read (current_revision_slot),
    KEY idx_revision_object_revision (project_id, file_id, revision_id, current_read),
    CONSTRAINT fk_revision_object_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_revision_object_version
        FOREIGN KEY (file_id, object_version_id) REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_revision_object_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_revision_object_current CHECK (current_read IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE data_file_resources
    ADD COLUMN current_revision_id BIGINT NULL AFTER version_no;

ALTER TABLE data_model_integrations
    ADD COLUMN section_node_id BIGINT NULL AFTER model_file_id,
    ADD COLUMN published_revision_id BIGINT NULL AFTER section_node_id,
    ADD COLUMN archived_at TIMESTAMP NULL AFTER published_revision_id,
    ADD COLUMN archived_by BIGINT NULL AFTER archived_at;

ALTER TABLE core_project_business_profiles
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER business_remark;

CREATE TABLE collab_model_upload_sessions (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    project_id BIGINT NOT NULL,
    model_id BIGINT NULL,
    member_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    workspace_session_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model_name VARCHAR(255) NULL,
    section_node_id BIGINT NULL,
    remark VARCHAR(1000) NULL,
    declared_name VARCHAR(255) NOT NULL,
    declared_content_type VARCHAR(128) NOT NULL,
    declared_size_bytes BIGINT NOT NULL,
    client_checksum VARCHAR(128) NULL,
    upload_ticket_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    upload_ticket_expires_at TIMESTAMP NOT NULL,
    staging_object_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PREPARED',
    expires_at TIMESTAMP NOT NULL,
    uploaded_at TIMESTAMP NULL,
    finalized_at TIMESTAMP NULL,
    aborted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_upload_idempotency (project_id, member_id, idempotency_key),
    UNIQUE KEY uk_collab_upload_ticket_hash (upload_ticket_hash),
    UNIQUE KEY uk_collab_upload_staging_object (staging_object_id),
    KEY idx_collab_upload_expiry (status, expires_at),
    CONSTRAINT fk_collab_upload_workspace
        FOREIGN KEY (
            project_id, workspace_session_id, member_id, user_id, member_auth_version
        ) REFERENCES collab_workspace_sessions (
            project_id, id, member_id, user_id, member_auth_version
        ),
    CONSTRAINT fk_collab_upload_model
        FOREIGN KEY (project_id, model_id) REFERENCES data_model_integrations (project_id, id),
    CONSTRAINT fk_collab_upload_section
        FOREIGN KEY (project_id, section_node_id) REFERENCES masterdata_section_nodes (project_id, id),
    CONSTRAINT fk_collab_upload_staging_object
        FOREIGN KEY (staging_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_collab_upload_size CHECK (declared_size_bytes > 0),
    CONSTRAINT chk_collab_upload_status
        CHECK (status IN ('PREPARED', 'UPLOADED', 'FINALIZED', 'ABORTED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_asset_access_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    handle_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workspace_session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    action_code VARCHAR(32) NOT NULL,
    revision_id BIGINT NULL,
    revision_checksum VARCHAR(128) NULL,
    legacy_file_id BIGINT NULL,
    legacy_object_version_id BIGINT NULL,
    legacy_checksum VARCHAR(128) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_asset_handle_hash (handle_hash),
    KEY idx_collab_asset_member (project_id, member_id, member_auth_version, status),
    KEY idx_collab_asset_expiry (status, expires_at),
    CONSTRAINT fk_collab_asset_workspace
        FOREIGN KEY (
            project_id, workspace_session_id, member_id, user_id, member_auth_version
        ) REFERENCES collab_workspace_sessions (
            project_id, id, member_id, user_id, member_auth_version
        ),
    CONSTRAINT fk_collab_asset_revision
        FOREIGN KEY (project_id, revision_id) REFERENCES data_file_revisions (project_id, id),
    CONSTRAINT fk_collab_asset_legacy_file
        FOREIGN KEY (project_id, legacy_file_id) REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_collab_asset_legacy_object
        FOREIGN KEY (legacy_file_id, legacy_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT chk_collab_asset_action CHECK (action_code IN ('PREVIEW', 'DOWNLOAD')),
    CONSTRAINT chk_collab_asset_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_collab_asset_target CHECK (
        (
            revision_id IS NOT NULL
            AND revision_checksum IS NOT NULL
            AND legacy_file_id IS NULL
            AND legacy_object_version_id IS NULL
            AND legacy_checksum IS NULL
        )
        OR
        (
            revision_id IS NULL
            AND revision_checksum IS NULL
            AND legacy_file_id IS NOT NULL
            AND legacy_object_version_id IS NOT NULL
            AND legacy_checksum IS NOT NULL
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE visualization_lightweight_jobs
    ADD COLUMN source_revision_id BIGINT NULL AFTER source_object_version_id,
    ADD KEY idx_vlj_source_revision (source_revision_id),
    ADD UNIQUE KEY uk_vlj_project_job_revision (project_id, id, source_revision_id);

ALTER TABLE visualization_conversion_jobs
    ADD COLUMN source_revision_id BIGINT NULL AFTER source_object_version_id,
    ADD KEY idx_conversion_source_revision (source_revision_id);

ALTER TABLE collab_viewer_sessions
    ADD COLUMN revision_id BIGINT NULL AFTER job_id,
    ADD COLUMN revision_checksum VARCHAR(128) NULL AFTER revision_id;
