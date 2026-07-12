-- BIM-LW1A: provider-neutral preview jobs with native GLB / self-contained GLTF artifacts.

CREATE TABLE visualization_conversion_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    asset_uuid CHAR(36) NULL,
    source_object_version_id BIGINT NOT NULL,
    preview_profile VARCHAR(32) NOT NULL,
    selected_provider VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL,
    progress_percent INT NOT NULL DEFAULT 0,
    idempotency_key CHAR(64) NOT NULL,
    last_error_code VARCHAR(64) NULL,
    last_error_message VARCHAR(512) NULL,
    requested_by BIGINT NULL,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    delete_token BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_conversion_job_idempotency_token (idempotency_key, delete_token),
    KEY idx_conversion_job_project_status (project_id, status, deleted),
    KEY idx_conversion_job_file_profile (file_id, preview_profile, selected_provider, deleted),
    KEY idx_conversion_job_source_version (source_object_version_id),
    CONSTRAINT fk_conversion_job_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_conversion_job_file FOREIGN KEY (file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_conversion_job_source_version FOREIGN KEY (source_object_version_id) REFERENCES data_file_object_versions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_conversion_attempts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    conversion_job_id BIGINT NOT NULL,
    provider VARCHAR(32) NOT NULL,
    attempt_no INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    started_at TIMESTAMP NULL,
    completed_at TIMESTAMP NULL,
    failure_code VARCHAR(64) NULL,
    failure_message VARCHAR(512) NULL,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    delete_token BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_conversion_attempt_job_no_token (conversion_job_id, attempt_no, delete_token),
    KEY idx_conversion_attempt_status (status, updated_at),
    CONSTRAINT fk_conversion_attempt_job FOREIGN KEY (conversion_job_id) REFERENCES visualization_conversion_jobs (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE data_file_derivatives
    ADD COLUMN conversion_job_id BIGINT NULL AFTER file_id,
    ADD COLUMN source_object_version_id BIGINT NULL AFTER conversion_job_id,
    ADD KEY idx_file_derivative_conversion_job (conversion_job_id),
    ADD KEY idx_file_derivative_source_version (source_object_version_id),
    ADD CONSTRAINT fk_file_derivative_conversion_job FOREIGN KEY (conversion_job_id) REFERENCES visualization_conversion_jobs (id),
    ADD CONSTRAINT fk_file_derivative_source_version FOREIGN KEY (source_object_version_id) REFERENCES data_file_object_versions (id);

ALTER TABLE data_preview_artifacts
    ADD COLUMN conversion_job_id BIGINT NULL AFTER file_id,
    ADD COLUMN source_object_version_id BIGINT NULL AFTER conversion_job_id,
    ADD KEY idx_preview_artifact_conversion_job (conversion_job_id),
    ADD KEY idx_preview_artifact_source_version (source_object_version_id),
    ADD CONSTRAINT fk_preview_artifact_conversion_job FOREIGN KEY (conversion_job_id) REFERENCES visualization_conversion_jobs (id),
    ADD CONSTRAINT fk_preview_artifact_source_version FOREIGN KEY (source_object_version_id) REFERENCES data_file_object_versions (id);

CREATE TABLE visualization_artifact_tickets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket CHAR(32) NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    artifact_id BIGINT NOT NULL,
    conversion_job_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    action VARCHAR(32) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    used_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_visualization_artifact_ticket (ticket),
    KEY idx_visualization_artifact_ticket_scope (user_id, project_id, artifact_id, action),
    KEY idx_visualization_artifact_ticket_expiry (status, expires_at),
    CONSTRAINT fk_visualization_ticket_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_visualization_ticket_file FOREIGN KEY (file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_visualization_ticket_artifact FOREIGN KEY (artifact_id) REFERENCES data_preview_artifacts (id),
    CONSTRAINT fk_visualization_ticket_job FOREIGN KEY (conversion_job_id) REFERENCES visualization_conversion_jobs (id),
    CONSTRAINT fk_visualization_ticket_user FOREIGN KEY (user_id) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
