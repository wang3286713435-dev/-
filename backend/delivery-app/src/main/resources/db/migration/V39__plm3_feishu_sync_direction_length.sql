ALTER TABLE core_project_business_profiles
    MODIFY COLUMN last_sync_direction VARCHAR(32) NULL;

ALTER TABLE core_project_feishu_sync_events
    MODIFY COLUMN sync_direction VARCHAR(32) NOT NULL;
