-- Unified current-revision thumbnail bindings and short-lived access tickets.
-- Physical storage coordinates remain owned by data_storage_objects and are
-- deliberately absent from both ledgers.

CREATE TABLE data_file_thumbnail_bindings (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    thumbnail_storage_object_id BIGINT NOT NULL,
    source_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_reference_id BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'READY',
    content_type VARCHAR(128) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    width_px INT UNSIGNED NULL,
    height_px INT UNSIGNED NULL,
    current_token TINYINT UNSIGNED NULL DEFAULT 0,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_thumbnail_current (
        project_id, file_id, revision_id, current_token
    ),
    UNIQUE KEY uk_file_thumbnail_source (
        source_type, source_reference_id, thumbnail_storage_object_id
    ),
    KEY idx_file_thumbnail_revision (
        project_id, file_id, revision_id, status
    ),
    KEY idx_file_thumbnail_object (thumbnail_storage_object_id),
    CONSTRAINT fk_file_thumbnail_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_file_thumbnail_source_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_thumbnail_object
        FOREIGN KEY (thumbnail_storage_object_id)
        REFERENCES data_storage_objects (id),
    CONSTRAINT chk_file_thumbnail_source_type CHECK (
        source_type IN ('BIM_LIGHTWEIGHT', 'FILE_PREVIEW')
    ),
    CONSTRAINT chk_file_thumbnail_status CHECK (
        status IN ('READY', 'SUPERSEDED')
    ),
    CONSTRAINT chk_file_thumbnail_current CHECK (
        (status = 'READY' AND current_token = 0)
        OR (status = 'SUPERSEDED' AND current_token IS NULL)
    ),
    CONSTRAINT chk_file_thumbnail_content CHECK (
        content_type LIKE 'image/%' AND size_bytes > 0
    ),
    CONSTRAINT chk_file_thumbnail_dimensions CHECK (
        (width_px IS NULL OR width_px > 0)
        AND (height_px IS NULL OR height_px > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_thumbnail_access_tickets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    handle_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    surface VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    member_id BIGINT NULL,
    member_auth_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    opaque_file_id VARCHAR(191) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_id BIGINT NOT NULL,
    opaque_revision_id VARCHAR(191) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    binding_row_version BIGINT UNSIGNED NOT NULL,
    thumbnail_storage_object_id BIGINT NOT NULL,
    source_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_reference_id BIGINT NOT NULL,
    content_type VARCHAR(128) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP(6) NOT NULL,
    last_used_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_file_thumbnail_ticket_handle (handle_hash),
    KEY idx_file_thumbnail_ticket_expiry (status, expires_at),
    KEY idx_file_thumbnail_ticket_scope (surface, user_id, project_id, file_id),
    KEY idx_file_thumbnail_ticket_binding (binding_id),
    CONSTRAINT fk_file_thumbnail_ticket_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_file_thumbnail_ticket_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_file_thumbnail_ticket_source_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_thumbnail_ticket_binding
        FOREIGN KEY (binding_id) REFERENCES data_file_thumbnail_bindings (id),
    CONSTRAINT fk_file_thumbnail_ticket_object
        FOREIGN KEY (thumbnail_storage_object_id)
        REFERENCES data_storage_objects (id),
    CONSTRAINT chk_file_thumbnail_ticket_surface CHECK (
        surface IN ('COLLAB', 'MOBILE')
    ),
    CONSTRAINT chk_file_thumbnail_ticket_source CHECK (
        source_type IN ('BIM_LIGHTWEIGHT', 'FILE_PREVIEW')
    ),
    CONSTRAINT chk_file_thumbnail_ticket_status CHECK (
        status IN ('ACTIVE', 'EXPIRED', 'REVOKED')
    ),
    CONSTRAINT chk_file_thumbnail_ticket_content CHECK (
        content_type LIKE 'image/%' AND size_bytes > 0
    ),
    CONSTRAINT chk_file_thumbnail_ticket_session CHECK (
        session_id > 0
        AND member_auth_version >= 0
        AND (member_id IS NULL OR member_id > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
