-- Canonical, separately assignable browser-upload actions.
-- Existing roles inherit the same scope as their established file-management
-- permission; later role edits can independently revoke either action.

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:UPLOAD', '上传文件', 'data-steward'
WHERE NOT EXISTS (
    SELECT 1 FROM core_permissions WHERE code = 'FILE:UPLOAD'
);

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:UPLOAD_VERSION', '上传文件新版本', 'data-steward'
WHERE NOT EXISTS (
    SELECT 1 FROM core_permissions WHERE code = 'FILE:UPLOAD_VERSION'
);

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, created_by, updated_by, deleted
)
SELECT file_manage.role_id, upload_action.id, file_manage.data_scope,
       file_manage.created_by, file_manage.updated_by, 0
FROM core_role_permissions file_manage
JOIN core_permissions managed_permission
  ON managed_permission.id = file_manage.permission_id
 AND managed_permission.code = 'DATA_STEWARD_FILE_MANAGE'
 AND managed_permission.deleted = 0
JOIN core_permissions upload_action
  ON upload_action.code IN ('FILE:UPLOAD', 'FILE:UPLOAD_VERSION')
 AND upload_action.deleted = 0
WHERE file_manage.deleted = 0
  AND NOT EXISTS (
      SELECT 1
      FROM core_role_permissions existing
      WHERE existing.role_id = file_manage.role_id
        AND existing.permission_id = upload_action.id
  );
