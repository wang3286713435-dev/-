-- M3Y-4: persisted autopilot state and path-free scan stability evidence.

ALTER TABLE data_asset_project_path_mappings
    ADD COLUMN last_patrol_attempt_at TIMESTAMP NULL,
    ADD COLUMN last_patrol_completed_at TIMESTAMP NULL,
    ADD KEY idx_asset_path_mapping_patrol_rotation (enabled, last_patrol_attempt_at, id);

ALTER TABLE data_objectification_jobs
    ADD COLUMN autopilot_managed TINYINT NOT NULL DEFAULT 0 AFTER continue_on_failure,
    ADD KEY idx_objectification_job_autopilot_active (autopilot_managed, job_status, created_at);

CREATE TABLE data_objectification_autopilot (
    id TINYINT PRIMARY KEY,
    autopilot_status VARCHAR(32) NOT NULL DEFAULT 'STOPPED',
    operator_user_id BIGINT NULL,
    last_scan_task_id BIGINT NULL,
    last_scan_project_id BIGINT NULL,
    last_scan_completed_at TIMESTAMP NULL,
    last_tick_at TIMESTAMP NULL,
    last_created_job_id BIGINT NULL,
    last_project_id BIGINT NULL,
    last_candidate_count BIGINT NOT NULL DEFAULT 0,
    last_outcome_code VARCHAR(64) NULL,
    last_outcome_message VARCHAR(255) NULL,
    pause_reason VARCHAR(255) NULL,
    scheduler_lease_owner VARCHAR(128) NULL,
    scheduler_lease_until TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_objectification_autopilot_operator
        FOREIGN KEY (operator_user_id) REFERENCES core_users (id),
    CONSTRAINT fk_objectification_autopilot_scan_task
        FOREIGN KEY (last_scan_task_id) REFERENCES data_asset_scan_tasks (id),
    CONSTRAINT fk_objectification_autopilot_scan_project
        FOREIGN KEY (last_scan_project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_objectification_autopilot_job
        FOREIGN KEY (last_created_job_id) REFERENCES data_objectification_jobs (id),
    CONSTRAINT fk_objectification_autopilot_project
        FOREIGN KEY (last_project_id) REFERENCES core_projects (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO data_objectification_autopilot (
    id, autopilot_status, last_candidate_count, last_outcome_code, last_outcome_message
) VALUES (
    1, 'STOPPED', 0, 'AUTOPILOT_NOT_STARTED', '自动对象化尚未启动。'
);

CREATE TABLE data_objectification_scan_observations (
    file_id BIGINT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    scan_task_id BIGINT NOT NULL,
    observed_size_bytes BIGINT NOT NULL DEFAULT 0,
    observed_mtime_millis BIGINT NOT NULL DEFAULT 0,
    readable TINYINT NOT NULL DEFAULT 0,
    stable TINYINT NOT NULL DEFAULT 0,
    complete_mapping_scan TINYINT NOT NULL DEFAULT 0,
    source_state_gate_applied TINYINT NOT NULL DEFAULT 0,
    observed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_objectification_scan_project_stable (project_id, stable, observed_at),
    KEY idx_objectification_scan_task (scan_task_id),
    CONSTRAINT fk_objectification_scan_file
        FOREIGN KEY (file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_objectification_scan_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_objectification_scan_task
        FOREIGN KEY (scan_task_id) REFERENCES data_asset_scan_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
