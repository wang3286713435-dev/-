-- Gate A makes project entry and member visibility explicit DataHub-owned capabilities.
-- This is intentionally limited to the minimum read/entry baseline.

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
)
SELECT role.id, permission.id, 'PROJECT', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.code IN (
      'COLLAB:ENTER:PROJECT',
      'TEAM:VIEW:PROJECT'
  )
 AND permission.deleted = 0
WHERE role.template_status = 'ACTIVE'
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;
