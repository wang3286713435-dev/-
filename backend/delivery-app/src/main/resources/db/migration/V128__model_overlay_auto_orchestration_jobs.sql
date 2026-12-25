-- V128: Expand-only table for auto-orchestrated multi-discipline IFC overlay jobs.
-- Zero modifications to existing tables; fully backward compatible with V127 JARs.

CREATE TABLE visualization_model_overlay_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_handle VARCHAR(72) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    name VARCHAR(256) NOT NULL,
    storey_label VARCHAR(128) NULL,
    workspace_mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'TEMPORARY',
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PREPARING',
    file_handles_json TEXT NOT NULL,
    reference_file_handle VARCHAR(256) NULL,
    expiry_days INT NOT NULL DEFAULT 14,
    generate_qr TINYINT(1) NOT NULL DEFAULT 1,
    total_member_count INT NOT NULL DEFAULT 0,
    ready_member_count INT NOT NULL DEFAULT 0,
    progress_percent INT NOT NULL DEFAULT 0,
    stage_message VARCHAR(512) NULL,
    failure_code VARCHAR(128) NULL,
    failure_message VARCHAR(512) NULL,
    overlay_handle VARCHAR(72) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_overlay_job_handle (job_handle),
    KEY idx_model_overlay_job_project_status (project_id, status, updated_at),
    KEY idx_model_overlay_job_status_updated (status, updated_at),
    CONSTRAINT fk_model_overlay_job_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_model_overlay_job_workspace_mode
        CHECK (workspace_mode IN ('TEMPORARY', 'FORMAL')),
    CONSTRAINT chk_model_overlay_job_status
        CHECK (status IN ('PREPARING', 'FINALIZING', 'COMPLETED', 'FAILED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
