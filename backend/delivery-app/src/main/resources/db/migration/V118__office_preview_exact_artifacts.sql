-- Office uses the established persistent task queue, with independent exact source/PDF identities.
ALTER TABLE data_collaboration_file_tasks
    DROP CHECK chk_collab_file_task_type,
    DROP CHECK chk_collab_file_task_expiry,
    DROP CHECK chk_collab_file_task_target,
    ADD CONSTRAINT chk_collab_file_task_type CHECK (task_type IN ('DIRECTORY_COPY','ZIP','BATCH','OFFICE_PREVIEW')),
    ADD CONSTRAINT chk_collab_file_task_expiry CHECK (
        (task_type='ZIP' AND expires_at=TIMESTAMPADD(HOUR,24,requested_at)) OR
        (task_type IN ('DIRECTORY_COPY','BATCH','OFFICE_PREVIEW') AND expires_at IS NULL)),
    ADD CONSTRAINT chk_collab_file_task_target CHECK (
        (task_type IN ('ZIP','OFFICE_PREVIEW') AND action_code IS NULL AND target_directory_id IS NULL
            AND target_name IS NULL AND expected_target_row_version IS NULL) OR
        (task_type='DIRECTORY_COPY' AND action_code='COPY' AND target_directory_id IS NOT NULL
            AND target_name IS NOT NULL AND target_name<>'' AND expected_target_row_version>=0) OR
        (task_type='BATCH' AND action_code IN ('MOVE','COPY') AND target_directory_id IS NOT NULL AND expected_target_row_version>=0) OR
        (task_type='BATCH' AND action_code='TRASH' AND target_directory_id IS NULL AND target_name IS NULL AND expected_target_row_version IS NULL));

ALTER TABLE data_preview_artifacts
    ADD COLUMN office_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN office_project_id BIGINT NULL,
    ADD COLUMN office_source_revision_id BIGINT NULL,
    ADD COLUMN office_source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN office_engine_profile VARCHAR(100) NULL,
    ADD COLUMN office_bucket VARCHAR(255) NULL,
    ADD COLUMN office_object_key VARCHAR(1024) NULL,
    ADD COLUMN office_object_version VARCHAR(255) NULL,
    ADD COLUMN office_error_code VARCHAR(64) NULL,
    ADD COLUMN office_task_uuid CHAR(36) NULL,
    ADD COLUMN office_lease_epoch BIGINT NOT NULL DEFAULT 0,
    ADD UNIQUE KEY uk_office_preview_identity (office_key),
    ADD KEY idx_office_preview_source (office_project_id,file_id,office_source_revision_id),
    ADD CONSTRAINT fk_office_preview_project FOREIGN KEY (office_project_id) REFERENCES core_projects(id),
    ADD CONSTRAINT fk_office_preview_revision FOREIGN KEY (office_source_revision_id) REFERENCES data_file_revisions(id),
    ADD CONSTRAINT chk_office_preview_identity CHECK (office_key IS NULL OR (
        artifact_type='OFFICE_PDF' AND office_project_id IS NOT NULL AND office_source_revision_id IS NOT NULL
        AND office_source_checksum IS NOT NULL AND office_engine_profile IS NOT NULL
        AND office_bucket IS NOT NULL AND office_object_key IS NOT NULL
        AND REGEXP_LIKE(office_key,'^[0-9a-f]{64}$','c')
        AND REGEXP_LIKE(office_source_checksum,'^[0-9a-f]{64}$','c'))),
    ADD CONSTRAINT chk_office_preview_ready CHECK (office_key IS NULL OR preview_status<>'AVAILABLE' OR (
        office_object_version IS NOT NULL AND checksum IS NOT NULL AND size_bytes>0
        AND content_type='application/pdf' AND storage_state='OBJECT_STORED'));

-- Freeze a generated PDF alongside the existing source/session/permission snapshot.
ALTER TABLE collab_asset_access_sessions
    ADD COLUMN office_preview_artifact_id BIGINT NULL,
    ADD CONSTRAINT fk_collab_office_preview FOREIGN KEY (office_preview_artifact_id) REFERENCES data_preview_artifacts(id);

-- Durable object-write intent survives a converter/upload crash; only its owner lease can publish it.
CREATE TABLE data_office_preview_object_intents (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    artifact_id BIGINT NOT NULL,
    lease_epoch BIGINT NOT NULL,
    bucket VARCHAR(255) NOT NULL,
    object_key VARCHAR(1024) NOT NULL,
    object_version VARCHAR(255) NULL,
    checksum CHAR(64) NULL,
    size_bytes BIGINT NULL,
    state VARCHAR(24) NOT NULL DEFAULT 'PLANNED',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_office_attempt (artifact_id, lease_epoch),
    CONSTRAINT fk_office_attempt_artifact FOREIGN KEY (artifact_id) REFERENCES data_preview_artifacts(id),
    CONSTRAINT chk_office_attempt_state CHECK (state IN ('PLANNED','VERIFIED','PUBLISHED','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
