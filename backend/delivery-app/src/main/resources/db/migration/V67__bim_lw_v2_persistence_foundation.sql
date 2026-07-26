-- BIM-LW V2 provider-neutral persistence foundation.
-- Physical storage locations remain owned by data_storage_objects. These tables
-- only retain opaque IDs and exact canonical model/revision/object bindings.

ALTER TABLE data_model_integrations
    ADD UNIQUE KEY uk_bim_lw_model_scope (project_id, id, model_file_id);

ALTER TABLE data_file_revision_objects
    ADD UNIQUE KEY uk_bim_lw_source_binding (
        project_id, file_id, revision_id, object_version_id, id
    );

CREATE TABLE visualization_bim_lw_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_revision_object_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    package_schema_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_size_bytes BIGINT UNSIGNED NOT NULL,
    source_mime_type VARCHAR(128) NULL,
    status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_job_key (job_key),
    UNIQUE KEY uk_bim_lw_job_target (
        project_id, model_id, revision_id, source_object_version_id,
        desired_profile, package_schema_version
    ),
    UNIQUE KEY uk_bim_lw_job_scope (
        id, project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile
    ),
    KEY idx_bim_lw_job_status (status, updated_at),
    CONSTRAINT fk_bim_lw_job_model
        FOREIGN KEY (project_id, model_id, file_id)
        REFERENCES data_model_integrations (project_id, id, model_file_id),
    CONSTRAINT fk_bim_lw_job_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_bim_lw_job_source_binding
        FOREIGN KEY (
            project_id, file_id, revision_id,
            source_object_version_id, source_revision_object_id
        ) REFERENCES data_file_revision_objects (
            project_id, file_id, revision_id, object_version_id, id
        ),
    CONSTRAINT fk_bim_lw_job_source_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT chk_bim_lw_job_key
        CHECK (job_key REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_job_checksum
        CHECK (source_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_job_size CHECK (source_size_bytes > 0),
    CONSTRAINT chk_bim_lw_job_profile CHECK (desired_profile = 'BIM_VIEW'),
    CONSTRAINT chk_bim_lw_job_status CHECK (
        status IN (
            'PENDING', 'RUNNING', 'READY', 'RETRYABLE_FAILED',
            'FINAL_FAILED', 'OUTCOME_UNKNOWN', 'CANCELED', 'SUPERSEDED'
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_attempts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    attempt_no INT UNSIGNED NOT NULL,
    provider_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    worker_build_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider_version VARCHAR(128) NULL,
    config_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'QUEUED',
    lease_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    fencing_token CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    lease_owner VARCHAR(128) NULL,
    lease_expires_at TIMESTAMP NULL,
    started_at TIMESTAMP NULL,
    finished_at TIMESTAMP NULL,
    failure_code VARCHAR(96) NULL,
    failure_message VARCHAR(1000) NULL,
    active_job_id BIGINT
        GENERATED ALWAYS AS (
            CASE
                WHEN status IN (
                    'QUEUED', 'RUNNING', 'VALIDATING',
                    'PUBLISHING', 'OUTCOME_UNKNOWN'
                ) THEN job_id
                ELSE NULL
            END
        ) STORED,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_attempt_no (job_id, attempt_no),
    UNIQUE KEY uk_bim_lw_attempt_scope (job_id, id),
    UNIQUE KEY uk_bim_lw_attempt_fence (fencing_token),
    UNIQUE KEY uk_bim_lw_attempt_active_job (active_job_id),
    KEY idx_bim_lw_attempt_lease (status, lease_expires_at),
    CONSTRAINT fk_bim_lw_attempt_job FOREIGN KEY (job_id)
        REFERENCES visualization_bim_lw_jobs (id),
    CONSTRAINT chk_bim_lw_attempt_no CHECK (attempt_no > 0),
    CONSTRAINT chk_bim_lw_attempt_config
        CHECK (config_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_attempt_fence
        CHECK (fencing_token REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_attempt_status CHECK (
        status IN (
            'QUEUED', 'RUNNING', 'VALIDATING', 'PUBLISHING',
            'SUCCEEDED', 'RETRYABLE_FAILED', 'FINAL_FAILED',
            'OUTCOME_UNKNOWN', 'CANCELED', 'SUPERSEDED'
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_artifact_sets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_storage_object_id BIGINT NOT NULL,
    manifest_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_size_bytes BIGINT UNSIGNED NOT NULL,
    manifest_content_type VARCHAR(128) NOT NULL DEFAULT 'application/json',
    status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STAGING',
    ready_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_artifact_attempt (attempt_id),
    UNIQUE KEY uk_bim_lw_artifact_digest (project_id, artifact_set_digest),
    UNIQUE KEY uk_bim_lw_artifact_scope (
        project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile, id
    ),
    KEY idx_bim_lw_artifact_status (status, updated_at),
    CONSTRAINT fk_bim_lw_artifact_job_scope
        FOREIGN KEY (
            job_id, project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile
        ) REFERENCES visualization_bim_lw_jobs (
            id, project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile
        ),
    CONSTRAINT fk_bim_lw_artifact_attempt
        FOREIGN KEY (job_id, attempt_id)
        REFERENCES visualization_bim_lw_attempts (job_id, id),
    CONSTRAINT fk_bim_lw_artifact_manifest
        FOREIGN KEY (manifest_storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_bim_lw_artifact_digest
        CHECK (artifact_set_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_manifest_checksum
        CHECK (manifest_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_manifest_size CHECK (manifest_size_bytes > 0),
    CONSTRAINT chk_bim_lw_artifact_status CHECK (
        status IN (
            'STAGING', 'VALIDATING', 'READY', 'FAILED',
            'CLEANUP_PENDING', 'CLEANED'
        )
    ),
    CONSTRAINT chk_bim_lw_artifact_ready_time CHECK (
        (status = 'READY' AND ready_at IS NOT NULL)
        OR (status <> 'READY' AND ready_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_component_identities (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    source_system VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_stable_id VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    component_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    component_local_sequence BIGINT UNSIGNED NOT NULL,
    component_local_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    first_seen_revision_id BIGINT NOT NULL,
    last_seen_revision_id BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    tombstoned_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_component_uuid (component_uuid),
    UNIQUE KEY uk_bim_lw_component_source (
        project_id, model_id, source_system, source_stable_id
    ),
    UNIQUE KEY uk_bim_lw_component_sequence (
        project_id, model_id, component_local_sequence
    ),
    UNIQUE KEY uk_bim_lw_component_code (
        project_id, model_id, component_local_code
    ),
    KEY idx_bim_lw_component_status (project_id, model_id, status),
    CONSTRAINT fk_bim_lw_component_model
        FOREIGN KEY (project_id, model_id, file_id)
        REFERENCES data_model_integrations (project_id, id, model_file_id),
    CONSTRAINT fk_bim_lw_component_first_revision
        FOREIGN KEY (project_id, file_id, first_seen_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_bim_lw_component_last_revision
        FOREIGN KEY (project_id, file_id, last_seen_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT chk_bim_lw_component_sequence CHECK (component_local_sequence > 0),
    CONSTRAINT chk_bim_lw_component_code CHECK (
        component_local_code REGEXP '^[A-Z0-9._-]+$'
    ),
    CONSTRAINT chk_bim_lw_component_status CHECK (
        status IN ('ACTIVE', 'TOMBSTONED')
    ),
    CONSTRAINT chk_bim_lw_component_tombstone CHECK (
        (status = 'TOMBSTONED' AND tombstoned_at IS NOT NULL)
        OR (status = 'ACTIVE' AND tombstoned_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_artifact_slots (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    artifact_set_id BIGINT NOT NULL,
    slot_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_object_id BIGINT NOT NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    content_type VARCHAR(128) NOT NULL,
    verification_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'STAGED',
    verified_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_artifact_slot (artifact_set_id, slot_code),
    KEY idx_bim_lw_artifact_slot_object (storage_object_id),
    CONSTRAINT fk_bim_lw_artifact_slot_set FOREIGN KEY (artifact_set_id)
        REFERENCES visualization_bim_lw_artifact_sets (id),
    CONSTRAINT fk_bim_lw_artifact_slot_object
        FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_bim_lw_artifact_slot_code CHECK (
        slot_code IN (
            'FRAGMENTS_MODEL', 'PROPERTIES', 'RELATIONS', 'COMPONENT_INDEX',
            'MODEL_METADATA', 'QUALITY_REPORT', 'THUMBNAIL_IMAGE', 'PREVIEW_IMAGE'
        )
    ),
    CONSTRAINT chk_bim_lw_artifact_slot_checksum
        CHECK (checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_artifact_slot_size CHECK (size_bytes > 0),
    CONSTRAINT chk_bim_lw_artifact_slot_status CHECK (
        verification_status IN ('STAGED', 'VERIFIED', 'FAILED', 'CLEANED')
    ),
    CONSTRAINT chk_bim_lw_artifact_slot_verified CHECK (
        (verification_status = 'VERIFIED' AND verified_at IS NOT NULL)
        OR (verification_status <> 'VERIFIED' AND verified_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_component_projection_headers (
    artifact_set_id BIGINT PRIMARY KEY,
    projection_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    artifact_set_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    row_count BIGINT UNSIGNED NOT NULL,
    component_index_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    properties_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    relations_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BUILDING',
    completed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_bim_lw_projection_header_set FOREIGN KEY (artifact_set_id)
        REFERENCES visualization_bim_lw_artifact_sets (id),
    CONSTRAINT chk_bim_lw_projection_set_digest
        CHECK (artifact_set_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_projection_index_digest
        CHECK (component_index_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_projection_properties_digest
        CHECK (properties_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_projection_relations_digest
        CHECK (relations_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_projection_status CHECK (
        status IN ('BUILDING', 'COMPLETE', 'FAILED')
    ),
    CONSTRAINT chk_bim_lw_projection_complete CHECK (
        (status = 'COMPLETE' AND completed_at IS NOT NULL)
        OR (status <> 'COMPLETE' AND completed_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_component_projection_rows (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    artifact_set_id BIGINT NOT NULL,
    component_local_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_system VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_stable_id VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    component_identity_id BIGINT NULL,
    mapping_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'UNMAPPED',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_projection_local (artifact_set_id, component_local_id),
    UNIQUE KEY uk_bim_lw_projection_source (artifact_set_id, source_stable_id),
    UNIQUE KEY uk_bim_lw_projection_identity (artifact_set_id, component_identity_id),
    KEY idx_bim_lw_projection_identity (component_identity_id),
    CONSTRAINT fk_bim_lw_projection_row_set FOREIGN KEY (artifact_set_id)
        REFERENCES visualization_bim_lw_artifact_sets (id),
    CONSTRAINT fk_bim_lw_projection_row_identity FOREIGN KEY (component_identity_id)
        REFERENCES visualization_bim_lw_component_identities (id),
    CONSTRAINT chk_bim_lw_projection_mapping CHECK (
        mapping_status IN ('MAPPED', 'UNMAPPED', 'AMBIGUOUS')
    ),
    CONSTRAINT chk_bim_lw_projection_identity_state CHECK (
        (mapping_status = 'MAPPED' AND component_identity_id IS NOT NULL)
        OR (mapping_status <> 'MAPPED' AND component_identity_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_ready_pointers (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    readiness_level VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    current_artifact_set_id BIGINT NOT NULL,
    previous_artifact_set_id BIGINT NULL,
    pointer_epoch BIGINT UNSIGNED NOT NULL DEFAULT 1,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    published_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_ready_scope (
        project_id, model_id, revision_id,
        source_object_version_id, desired_profile, readiness_level
    ),
    CONSTRAINT fk_bim_lw_ready_model
        FOREIGN KEY (project_id, model_id, file_id)
        REFERENCES data_model_integrations (project_id, id, model_file_id),
    CONSTRAINT fk_bim_lw_ready_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_bim_lw_ready_source
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_bim_lw_ready_current
        FOREIGN KEY (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, current_artifact_set_id
        ) REFERENCES visualization_bim_lw_artifact_sets (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, id
        ),
    CONSTRAINT fk_bim_lw_ready_previous
        FOREIGN KEY (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, previous_artifact_set_id
        ) REFERENCES visualization_bim_lw_artifact_sets (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, id
        ),
    CONSTRAINT chk_bim_lw_ready_level CHECK (
        readiness_level IN ('VISUAL', 'COLLAB')
    ),
    CONSTRAINT chk_bim_lw_ready_distinct CHECK (
        previous_artifact_set_id IS NULL
        OR previous_artifact_set_id <> current_artifact_set_id
    ),
    CONSTRAINT chk_bim_lw_ready_epoch CHECK (pointer_epoch > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_outbox (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(191) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    artifact_set_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_json JSON NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    delivery_attempts INT UNSIGNED NOT NULL DEFAULT 0,
    available_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_outbox_event (event_id),
    UNIQUE KEY uk_bim_lw_outbox_idempotency (idempotency_key),
    KEY idx_bim_lw_outbox_delivery (status, available_at),
    CONSTRAINT fk_bim_lw_outbox_artifact
        FOREIGN KEY (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, artifact_set_id
        ) REFERENCES visualization_bim_lw_artifact_sets (
            project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile, id
        ),
    CONSTRAINT chk_bim_lw_outbox_status CHECK (
        status IN ('PENDING', 'PUBLISHED', 'FAILED')
    ),
    CONSTRAINT chk_bim_lw_outbox_publish_time CHECK (
        (status = 'PUBLISHED' AND published_at IS NOT NULL)
        OR status <> 'PUBLISHED'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
