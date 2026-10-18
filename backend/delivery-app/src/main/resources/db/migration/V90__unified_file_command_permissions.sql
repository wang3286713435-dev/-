-- Canonical file-manager commands shared by DataHub, Collaboration and mobile.
-- Existing managed-file roles inherit the same project scope while every action
-- remains independently denyable through the unified authorization model.

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:CREATE_DIR', '新建文件夹', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:CREATE_DIR');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:COPY', '复制文件', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:COPY');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:MOVE', '移动文件或文件夹', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:MOVE');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:RENAME', '重命名文件或文件夹', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:RENAME');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:SWITCH_CURRENT', '切换当前文件版本', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:SWITCH_CURRENT');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:TRASH', '移入文件回收站', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:TRASH');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:RESTORE', '恢复文件或文件夹', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:RESTORE');

INSERT INTO core_permissions (code, name, module_code)
SELECT 'FILE:ZIP', '创建临时打包下载', 'data-steward'
WHERE NOT EXISTS (SELECT 1 FROM core_permissions WHERE code = 'FILE:ZIP');

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, created_by, updated_by, deleted
)
SELECT file_manage.role_id, file_action.id, file_manage.data_scope,
       file_manage.created_by, file_manage.updated_by, 0
FROM core_role_permissions file_manage
JOIN core_permissions managed_permission
  ON managed_permission.id = file_manage.permission_id
 AND managed_permission.code = 'DATA_STEWARD_FILE_MANAGE'
 AND managed_permission.deleted = 0
JOIN core_permissions file_action
  ON file_action.code IN (
      'FILE:CREATE_DIR', 'FILE:COPY', 'FILE:MOVE', 'FILE:RENAME',
      'FILE:SWITCH_CURRENT', 'FILE:TRASH', 'FILE:RESTORE', 'FILE:ZIP'
  )
 AND file_action.deleted = 0
WHERE file_manage.deleted = 0
  AND NOT EXISTS (
      SELECT 1
      FROM core_role_permissions existing
      WHERE existing.role_id = file_manage.role_id
        AND existing.permission_id = file_action.id
  );
