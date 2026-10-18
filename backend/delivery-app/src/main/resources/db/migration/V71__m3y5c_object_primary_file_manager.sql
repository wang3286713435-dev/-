-- M3Y-5C: per-file object-primary capabilities and pinned NAS-only downloads.
-- This migration is additive. It does not promote projects, rewrite logical paths,
-- create access tickets, copy objects, or mutate NAS/MinIO content.

ALTER TABLE data_file_resources
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER current_revision_id;

ALTER TABLE data_project_storage_workspaces
    ADD COLUMN cutover_generation BIGINT NOT NULL DEFAULT 0 AFTER failure_reason,
    ADD COLUMN legacy_readonly_enabled TINYINT NOT NULL DEFAULT 1 AFTER cutover_generation,
    ADD COLUMN cutover_at TIMESTAMP NULL AFTER legacy_readonly_enabled,
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER cutover_at,
    ADD KEY idx_project_storage_cutover (
        storage_mode, workspace_status, legacy_readonly_enabled, cutover_generation
    ),
    ADD CONSTRAINT chk_project_storage_legacy_readonly
        CHECK (legacy_readonly_enabled IN (0, 1));

ALTER TABLE data_file_source_bindings
    ADD UNIQUE KEY uk_file_source_binding_scope (project_id, file_id, id);

ALTER TABLE data_file_access_tickets
    ADD COLUMN source_binding_id BIGINT NULL AFTER source_object_version_id,
    ADD COLUMN source_binding_row_version BIGINT NULL AFTER source_binding_id,
    ADD COLUMN source_snapshot_size_bytes BIGINT NULL AFTER source_binding_row_version,
    ADD COLUMN source_snapshot_mtime_millis BIGINT NULL AFTER source_snapshot_size_bytes,
    ADD KEY idx_access_ticket_source_binding (
        project_id, file_id, source_binding_id, source_binding_row_version
    ),
    ADD CONSTRAINT fk_access_ticket_source_binding_scope
        FOREIGN KEY (project_id, file_id, source_binding_id)
        REFERENCES data_file_source_bindings (project_id, file_id, id),
    DROP CHECK chk_access_ticket_read_policy,
    DROP CHECK chk_access_ticket_read_binding,
    ADD CONSTRAINT chk_access_ticket_read_policy
        CHECK (read_policy IN (
            'STANDARD', 'MOBILE_MINIO_ONLY', 'OBJECT_VERSION_PINNED',
            'LEGACY_NAS_PINNED'
        )),
    ADD CONSTRAINT chk_access_ticket_read_binding
        CHECK (
            (
                read_policy = 'STANDARD'
                AND source_object_version_id IS NULL
                AND source_binding_id IS NULL
                AND source_binding_row_version IS NULL
                AND source_snapshot_size_bytes IS NULL
                AND source_snapshot_mtime_millis IS NULL
            )
            OR (
                read_policy IN ('MOBILE_MINIO_ONLY', 'OBJECT_VERSION_PINNED')
                AND source_object_version_id IS NOT NULL
                AND source_binding_id IS NULL
                AND source_binding_row_version IS NULL
                AND source_snapshot_size_bytes IS NULL
                AND source_snapshot_mtime_millis IS NULL
            )
            OR (
                read_policy = 'LEGACY_NAS_PINNED'
                AND action = 'DOWNLOAD'
                AND source_object_version_id IS NULL
                AND source_binding_id IS NOT NULL
                AND source_binding_row_version IS NOT NULL
                AND source_snapshot_size_bytes IS NOT NULL
                AND source_snapshot_size_bytes >= 0
                AND source_snapshot_mtime_millis IS NOT NULL
                AND source_snapshot_mtime_millis >= 0
            )
        );

CREATE TABLE data_file_copy_origins (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    source_file_id BIGINT NOT NULL,
    source_revision_id BIGINT NULL,
    source_object_version_id BIGINT NOT NULL,
    target_file_id BIGINT NOT NULL,
    target_revision_id BIGINT NOT NULL,
    target_object_version_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_copy_idempotency (project_id, created_by, idempotency_key),
    UNIQUE KEY uk_file_copy_target_revision (project_id, target_file_id, target_revision_id),
    KEY idx_file_copy_source (project_id, source_file_id, source_revision_id),
    KEY idx_file_copy_source_object (source_file_id, source_object_version_id),
    KEY idx_file_copy_target_object (target_file_id, target_object_version_id),
    CONSTRAINT fk_file_copy_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_file_copy_source_file
        FOREIGN KEY (project_id, source_file_id)
        REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_file_copy_target_file
        FOREIGN KEY (project_id, target_file_id)
        REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_file_copy_source_revision
        FOREIGN KEY (project_id, source_file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_file_copy_target_revision
        FOREIGN KEY (project_id, target_file_id, target_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_file_copy_source_object_version
        FOREIGN KEY (source_file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_copy_target_object_version
        FOREIGN KEY (target_file_id, target_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_copy_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_file_copy_distinct_identity
        CHECK (source_file_id <> target_file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
