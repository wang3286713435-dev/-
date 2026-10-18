-- BIM-LW1B: lease-based Blender worker and attempt-level artifact traceability.

ALTER TABLE visualization_conversion_jobs
    ADD COLUMN source_extension VARCHAR(16) NULL AFTER source_object_version_id,
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0 AFTER progress_percent,
    ADD COLUMN max_attempts INT NOT NULL DEFAULT 1 AFTER attempt_count,
    ADD COLUMN available_at TIMESTAMP NULL AFTER max_attempts,
    ADD COLUMN lease_owner VARCHAR(64) NULL AFTER available_at,
    ADD COLUMN lease_until TIMESTAMP NULL AFTER lease_owner,
    ADD COLUMN last_heartbeat_at TIMESTAMP NULL AFTER lease_until,
    ADD KEY idx_conversion_job_provider_queue (selected_provider, status, available_at, lease_until);

ALTER TABLE visualization_conversion_attempts
    ADD COLUMN duration_ms BIGINT NULL AFTER completed_at,
    ADD COLUMN output_glb_object_id BIGINT NULL AFTER duration_ms,
    ADD COLUMN thumbnail_object_id BIGINT NULL AFTER output_glb_object_id,
    ADD KEY idx_conversion_attempt_glb_object (output_glb_object_id),
    ADD KEY idx_conversion_attempt_thumbnail_object (thumbnail_object_id),
    ADD CONSTRAINT fk_conversion_attempt_glb_object
        FOREIGN KEY (output_glb_object_id) REFERENCES data_storage_objects (id),
    ADD CONSTRAINT fk_conversion_attempt_thumbnail_object
        FOREIGN KEY (thumbnail_object_id) REFERENCES data_storage_objects (id);

ALTER TABLE data_file_derivatives
    ADD COLUMN conversion_attempt_id BIGINT NULL AFTER conversion_job_id,
    ADD KEY idx_file_derivative_conversion_attempt (conversion_attempt_id),
    ADD CONSTRAINT fk_file_derivative_conversion_attempt
        FOREIGN KEY (conversion_attempt_id) REFERENCES visualization_conversion_attempts (id);

ALTER TABLE data_preview_artifacts
    ADD COLUMN conversion_attempt_id BIGINT NULL AFTER conversion_job_id,
    ADD KEY idx_preview_artifact_conversion_attempt (conversion_attempt_id),
    ADD CONSTRAINT fk_preview_artifact_conversion_attempt
        FOREIGN KEY (conversion_attempt_id) REFERENCES visualization_conversion_attempts (id);
