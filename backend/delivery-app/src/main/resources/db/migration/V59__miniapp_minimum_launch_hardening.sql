-- MINIAPP DB-0: minimum-launch hardening.
-- This migration keeps historical uploads and STANDARD access tickets intact.

ALTER TABLE mobile_file_upload_batches
    DROP CHECK chk_mobile_upload_batch_kind,
    DROP CHECK chk_mobile_upload_batch_size;

ALTER TABLE mobile_file_upload_batches
    ADD CONSTRAINT chk_mobile_upload_batch_kind
        CHECK (kind IN ('PHOTO', 'PDF', 'DOCUMENT')),
    ADD CONSTRAINT chk_mobile_upload_batch_size
        CHECK (
            (kind = 'PHOTO' AND expected_size BETWEEN 1 AND 9)
            OR (kind IN ('PDF', 'DOCUMENT') AND expected_size = 1)
        );

ALTER TABLE mobile_file_upload_requests
    ADD COLUMN content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER size_bytes,
    ADD COLUMN attempt_count INT UNSIGNED NOT NULL DEFAULT 1
        AFTER content_sha256,
    ADD CONSTRAINT chk_mobile_upload_content_sha256
        CHECK (
            content_sha256 IS NULL
            OR (
                CHAR_LENGTH(content_sha256) = 64
                AND content_sha256 REGEXP '^[0-9a-f]{64}$'
            )
        );

ALTER TABLE data_file_access_tickets
    ADD COLUMN read_policy VARCHAR(32) NOT NULL DEFAULT 'STANDARD'
        AFTER status,
    ADD COLUMN source_object_version_id BIGINT NULL
        AFTER read_policy,
    ADD KEY idx_access_ticket_file_source_version (file_id, source_object_version_id),
    ADD CONSTRAINT fk_access_ticket_project_file
        FOREIGN KEY (project_id, file_id)
        REFERENCES data_file_resources (project_id, id),
    ADD CONSTRAINT fk_access_ticket_source_object_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    ADD CONSTRAINT chk_access_ticket_read_policy
        CHECK (read_policy IN ('STANDARD', 'MOBILE_MINIO_ONLY')),
    ADD CONSTRAINT chk_access_ticket_read_binding
        CHECK (
            (read_policy = 'STANDARD' AND source_object_version_id IS NULL)
            OR (
                read_policy = 'MOBILE_MINIO_ONLY'
                AND source_object_version_id IS NOT NULL
            )
        );

INSERT INTO core_permissions (code, name, module_code)
SELECT 'DATA_STEWARD_FIELD_UPLOAD', '现场资料上传', 'data-steward'
WHERE NOT EXISTS (
    SELECT 1
    FROM core_permissions
    WHERE code = 'DATA_STEWARD_FIELD_UPLOAD'
);

UPDATE core_permissions
SET name = '现场资料上传',
    module_code = 'data-steward',
    deleted = 0
WHERE code = 'DATA_STEWARD_FIELD_UPLOAD';

INSERT INTO core_permissions (code, name, module_code)
SELECT 'VISUALIZATION_LIGHTWEIGHT_REQUEST', '申请模型轻量化', 'visualization'
WHERE NOT EXISTS (
    SELECT 1
    FROM core_permissions
    WHERE code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST'
);

UPDATE core_permissions
SET name = '申请模型轻量化',
    module_code = 'visualization',
    deleted = 0
WHERE code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST';

INSERT INTO core_role_permissions (role_id, permission_id)
SELECT role.id, permission.id
FROM core_roles role
JOIN core_permissions permission
  ON permission.code = 'DATA_STEWARD_FIELD_UPLOAD'
WHERE role.code IN ('PROJECT_ADMIN', 'DELIVERY_ENGINEER', 'PROJECT_VIEWER')
  AND role.deleted = 0
  AND NOT EXISTS (
      SELECT 1
      FROM core_role_permissions assignment
      WHERE assignment.role_id = role.id
        AND assignment.permission_id = permission.id
  );

UPDATE core_role_permissions assignment
JOIN core_roles role ON role.id = assignment.role_id
JOIN core_permissions permission ON permission.id = assignment.permission_id
SET assignment.deleted = 0
WHERE role.code IN ('PROJECT_ADMIN', 'DELIVERY_ENGINEER', 'PROJECT_VIEWER')
  AND permission.code = 'DATA_STEWARD_FIELD_UPLOAD';

INSERT INTO core_role_permissions (role_id, permission_id)
SELECT role.id, permission.id
FROM core_roles role
JOIN core_permissions permission
  ON permission.code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST'
WHERE role.code = 'PROJECT_ADMIN'
  AND role.deleted = 0
  AND NOT EXISTS (
      SELECT 1
      FROM core_role_permissions assignment
      WHERE assignment.role_id = role.id
        AND assignment.permission_id = permission.id
  );

UPDATE core_role_permissions assignment
JOIN core_roles role ON role.id = assignment.role_id
JOIN core_permissions permission ON permission.id = assignment.permission_id
SET assignment.deleted = 0
WHERE role.code = 'PROJECT_ADMIN'
  AND permission.code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST';
