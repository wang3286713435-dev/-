-- Existing project names, free-text managers and memberships are left intact.
SET SESSION lock_wait_timeout = 15;

ALTER TABLE core_projects
    ADD COLUMN project_manager_user_id BIGINT NULL AFTER project_manager_name,
    ADD KEY idx_core_project_manager_user (project_manager_user_id),
    ADD CONSTRAINT fk_core_project_manager_user FOREIGN KEY (project_manager_user_id) REFERENCES core_users(id);

ALTER TABLE data_nas_root_discoveries
    ADD COLUMN admission_request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT ck_nas_discovery_admission_request
        CHECK (admission_request_digest IS NULL OR admitted_project_id IS NOT NULL);
