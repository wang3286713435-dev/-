ALTER TABLE core_project_business_profiles
    ADD COLUMN contract_client_name VARCHAR(255) NULL AFTER project_id,
    ADD COLUMN project_progress_percent DECIMAL(5, 2) NULL AFTER received_amount,
    ADD COLUMN source_payment_progress_percent DECIMAL(5, 2) NULL AFTER project_progress_percent,
    ADD COLUMN stage_payment_summary_json TEXT NULL AFTER business_remark,
    ADD COLUMN feishu_record_id VARCHAR(128) NULL AFTER stage_payment_summary_json,
    ADD COLUMN feishu_last_modified_at TIMESTAMP NULL AFTER feishu_record_id,
    ADD COLUMN profile_source VARCHAR(32) NOT NULL DEFAULT 'PLATFORM' AFTER feishu_last_modified_at,
    ADD COLUMN last_sync_direction VARCHAR(16) NULL AFTER profile_source,
    ADD COLUMN last_synced_at TIMESTAMP NULL AFTER last_sync_direction;

CREATE TABLE IF NOT EXISTS core_project_feishu_sync_bindings (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    feishu_app_token VARCHAR(128) NOT NULL,
    feishu_table_id VARCHAR(128) NOT NULL,
    feishu_view_id VARCHAR(128) NULL,
    feishu_record_id VARCHAR(128) NOT NULL,
    project_code_field VARCHAR(128) NOT NULL DEFAULT '项目编号',
    project_name_field VARCHAR(128) NOT NULL DEFAULT '项目名称',
    sync_direction VARCHAR(32) NOT NULL DEFAULT 'BIDIRECTIONAL',
    sync_status VARCHAR(32) NOT NULL DEFAULT 'BOUND',
    last_feishu_modified_at TIMESTAMP NULL,
    last_synced_at TIMESTAMP NULL,
    last_error VARCHAR(1000) NULL,
    field_hash VARCHAR(128) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_project_feishu_sync_project (project_id, deleted),
    UNIQUE KEY uk_core_project_feishu_sync_record (feishu_app_token, feishu_table_id, feishu_record_id, deleted),
    KEY idx_core_project_feishu_sync_status (sync_status),
    CONSTRAINT fk_core_project_feishu_sync_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id)
);

CREATE TABLE IF NOT EXISTS core_project_feishu_sync_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NULL,
    binding_id BIGINT NULL,
    event_type VARCHAR(64) NOT NULL,
    sync_direction VARCHAR(16) NOT NULL,
    sync_status VARCHAR(32) NOT NULL,
    source_name VARCHAR(255) NULL,
    feishu_record_id VARCHAR(128) NULL,
    matched_by VARCHAR(32) NULL,
    changed_fields_json TEXT NULL,
    error_code VARCHAR(128) NULL,
    error_message VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    KEY idx_core_project_feishu_sync_events_project (project_id),
    KEY idx_core_project_feishu_sync_events_record (feishu_record_id),
    KEY idx_core_project_feishu_sync_events_status (sync_status),
    CONSTRAINT fk_core_project_feishu_sync_event_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id)
);
