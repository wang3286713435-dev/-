-- M3Y-5A: object-primary file invariant and stable logical directory baseline.
-- Existing NAS-backed projects remain LEGACY_HYBRID. New project workspaces are
-- promoted to OBJECT_PRIMARY by the application only after object storage is verified.

ALTER TABLE data_nas_directory_records
    ADD COLUMN parent_id BIGINT NULL AFTER project_id,
    ADD COLUMN sort_order INT NOT NULL DEFAULT 0 AFTER parent_relative_path,
    ADD COLUMN directory_mode VARCHAR(32) NOT NULL DEFAULT 'LEGACY_NAS' AFTER sort_order,
    ADD COLUMN root_node TINYINT NOT NULL DEFAULT 0 AFTER directory_mode;

INSERT INTO data_nas_directory_records (
    project_id, parent_id, relative_path, display_name, parent_relative_path,
    sort_order, directory_mode, root_node, status, created_by, updated_by
)
SELECT
    p.id, NULL, '', p.name, NULL,
    0, 'LEGACY_NAS', 1, 'ACTIVE', p.created_by, p.updated_by
FROM core_projects p
WHERE p.deleted = 0
  AND NOT EXISTS (
      SELECT 1
      FROM data_nas_directory_records d
      WHERE d.project_id = p.id
        AND d.relative_path_hash = SHA2('', 256)
        AND d.deleted = 0
  );

UPDATE data_nas_directory_records
SET parent_id = NULL,
    parent_relative_path = NULL,
    root_node = 1
WHERE relative_path = ''
  AND deleted = 0;

UPDATE data_nas_directory_records child
JOIN data_nas_directory_records parent
  ON parent.project_id = child.project_id
 AND parent.relative_path = COALESCE(child.parent_relative_path, '')
 AND parent.deleted = 0
SET child.parent_id = parent.id,
    child.root_node = 0
WHERE child.relative_path <> ''
  AND child.deleted = 0;

ALTER TABLE data_nas_directory_records
    ADD KEY idx_nas_directory_parent_status (project_id, parent_id, status, sort_order),
    ADD KEY idx_nas_directory_mode (project_id, directory_mode, status),
    ADD CONSTRAINT fk_nas_directory_parent
        FOREIGN KEY (parent_id) REFERENCES data_nas_directory_records (id);

ALTER TABLE data_file_resources
    ADD COLUMN logical_directory_id BIGINT NULL AFTER logical_path,
    ADD COLUMN logical_quarantine_record_id BIGINT NULL AFTER logical_directory_id,
    ADD KEY idx_data_file_logical_directory (project_id, logical_directory_id, process_status),
    ADD KEY idx_data_file_logical_quarantine (project_id, logical_quarantine_record_id),
    ADD UNIQUE KEY uk_data_file_logical_name_token (
        project_id, logical_directory_id, original_name, delete_token
    ),
    ADD CONSTRAINT fk_data_file_logical_directory
        FOREIGN KEY (logical_directory_id) REFERENCES data_nas_directory_records (id);

CREATE TABLE data_project_storage_workspaces (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    namespace_key CHAR(32) NOT NULL,
    root_directory_id BIGINT NOT NULL,
    marker_storage_object_id BIGINT NULL,
    storage_provider VARCHAR(32) NOT NULL DEFAULT 'MINIO',
    storage_mode VARCHAR(32) NOT NULL DEFAULT 'LEGACY_HYBRID',
    workspace_status VARCHAR(32) NOT NULL DEFAULT 'LEGACY_COMPATIBLE',
    failure_reason VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    delete_token BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_project_storage_workspace_token (project_id, delete_token),
    UNIQUE KEY uk_project_storage_namespace (namespace_key),
    KEY idx_project_storage_workspace_status (storage_mode, workspace_status),
    CONSTRAINT fk_project_storage_workspace_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_project_storage_workspace_root
        FOREIGN KEY (root_directory_id) REFERENCES data_nas_directory_records (id),
    CONSTRAINT fk_project_storage_workspace_marker
        FOREIGN KEY (marker_storage_object_id) REFERENCES data_storage_objects (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO data_project_storage_workspaces (
    project_id, namespace_key, root_directory_id, marker_storage_object_id,
    storage_provider, storage_mode, workspace_status, created_by, updated_by
)
SELECT
    p.id,
    REPLACE(UUID(), '-', ''),
    root.id,
    NULL,
    'MINIO',
    'LEGACY_HYBRID',
    'LEGACY_COMPATIBLE',
    p.created_by,
    p.updated_by
FROM core_projects p
JOIN data_nas_directory_records root
  ON root.project_id = p.id
 AND root.relative_path = ''
 AND root.root_node = 1
 AND root.deleted = 0
WHERE p.deleted = 0;
