ALTER TABLE core_project_feishu_sync_bindings
    ADD COLUMN delete_token BIGINT NOT NULL DEFAULT 0 AFTER deleted;

UPDATE core_project_feishu_sync_bindings
SET delete_token = id
WHERE deleted = 1;

ALTER TABLE core_project_feishu_sync_bindings
    ADD KEY idx_core_project_feishu_sync_bindings_project_fk (project_id);

ALTER TABLE core_project_feishu_sync_bindings
    DROP INDEX uk_core_project_feishu_sync_project;

ALTER TABLE core_project_feishu_sync_bindings
    DROP INDEX uk_core_project_feishu_sync_record;

ALTER TABLE core_project_feishu_sync_bindings
    ADD UNIQUE KEY uk_core_project_feishu_sync_project_token (project_id, delete_token),
    ADD UNIQUE KEY uk_core_project_feishu_sync_record_token (
        feishu_app_token, feishu_table_id, feishu_record_id, delete_token
    );
