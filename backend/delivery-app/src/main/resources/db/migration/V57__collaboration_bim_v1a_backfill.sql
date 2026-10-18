-- COLLAB-BIM-V1A conservative backfill.
-- Model files are deliberately excluded: a model revision needs independent
-- Viewer/source evidence and must not be inferred from catalog metadata alone.

INSERT INTO data_file_revisions (
    project_id,
    file_id,
    revision_no,
    version_label,
    supersedes_revision_id,
    source_upload_session_id,
    original_name,
    mime_type,
    size_bytes,
    checksum,
    remark,
    status,
    uploaded_by,
    uploaded_at,
    processed_at
)
SELECT
    f.project_id,
    f.id,
    1,
    'V1',
    NULL,
    CONCAT('LEGACY:PROVEN-V1:', f.id),
    f.original_name,
    f.mime_type,
    COALESCE(ov.size_bytes, f.size_bytes),
    COALESCE(ov.checksum, f.checksum),
    '存量可证明对象接入',
    'READY',
    f.created_by,
    f.created_at,
    COALESCE(f.processed_at, f.updated_at)
FROM data_file_resources f
JOIN data_file_object_versions ov
  ON ov.file_id = f.id
 AND ov.active = 1
 AND ov.deleted = 0
WHERE f.deleted = 0
  AND f.file_kind <> 'MODEL'
  AND COALESCE(ov.checksum, f.checksum) IS NOT NULL
  AND NOT EXISTS (
      SELECT 1
      FROM data_model_integrations m
      WHERE m.project_id = f.project_id
        AND m.model_file_id = f.id
        AND m.deleted = 0
  )
  AND NOT EXISTS (
      SELECT 1 FROM data_file_revisions r WHERE r.file_id = f.id
  )
  AND 1 = (
      SELECT COUNT(*)
      FROM data_file_object_versions x
      WHERE x.file_id = f.id AND x.active = 1 AND x.deleted = 0
  );

INSERT INTO data_file_revision_objects (
    project_id,
    file_id,
    revision_id,
    object_version_id,
    binding_type,
    current_read,
    created_by
)
SELECT
    r.project_id,
    r.file_id,
    r.id,
    ov.id,
    'LEGACY_PROVEN',
    1,
    r.uploaded_by
FROM data_file_revisions r
JOIN data_file_object_versions ov
  ON ov.file_id = r.file_id
 AND ov.active = 1
 AND ov.deleted = 0
WHERE r.revision_no = 1
  AND r.source_upload_session_id LIKE 'LEGACY:PROVEN-V1:%'
  AND NOT EXISTS (
      SELECT 1 FROM data_file_revision_objects ro WHERE ro.revision_id = r.id
  );

UPDATE data_file_resources f
JOIN data_file_revisions r
  ON r.project_id = f.project_id
 AND r.file_id = f.id
 AND r.revision_no = 1
 AND r.status = 'READY'
SET f.current_revision_id = r.id
WHERE f.current_revision_id IS NULL;

DELETE rp
FROM collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND rp.module_code IN ('FILE', 'BIM')
  AND NOT (
      (rp.module_code = 'FILE' AND rp.action_code IN ('VIEW', 'PREVIEW', 'DOWNLOAD'))
      OR (
          rp.module_code = 'BIM'
          AND rp.action_code IN ('VIEW', 'CREATE', 'DOWNLOAD', 'UPLOAD_VERSION')
      )
  );

UPDATE collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
SET rp.data_scope = 'PROJECT'
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND (
      (rp.module_code = 'FILE' AND rp.action_code IN ('VIEW', 'PREVIEW', 'DOWNLOAD'))
      OR (
          rp.module_code = 'BIM'
          AND rp.action_code IN ('VIEW', 'CREATE', 'DOWNLOAD', 'UPLOAD_VERSION')
      )
  );

INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT r.project_id, r.id, x.module_code, x.action_code, 'PROJECT', r.created_by
FROM collab_roles r
CROSS JOIN (
    SELECT 'FILE' AS module_code, 'VIEW' AS action_code
    UNION ALL SELECT 'FILE', 'PREVIEW'
    UNION ALL SELECT 'FILE', 'DOWNLOAD'
    UNION ALL SELECT 'BIM', 'VIEW'
    UNION ALL SELECT 'BIM', 'CREATE'
    UNION ALL SELECT 'BIM', 'DOWNLOAD'
    UNION ALL SELECT 'BIM', 'UPLOAD_VERSION'
) x
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND NOT EXISTS (
      SELECT 1
      FROM collab_role_permissions rp
      WHERE rp.project_id = r.project_id
        AND rp.role_id = r.id
        AND rp.module_code = x.module_code
        AND rp.action_code = x.action_code
  );

INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT r.project_id, r.id, x.module_code, x.action_code, 'PROJECT', r.created_by
FROM collab_roles r
CROSS JOIN (
    SELECT 'FILE' AS module_code, 'PREVIEW' AS action_code
    UNION ALL SELECT 'BIM', 'UPLOAD_VERSION'
    UNION ALL SELECT 'BUSINESS', 'VIEW'
    UNION ALL SELECT 'BUSINESS', 'EDIT'
    UNION ALL SELECT 'BIM', 'MOVE_NODE'
    UNION ALL SELECT 'BIM', 'ARCHIVE'
    UNION ALL SELECT 'BIM', 'RESTORE'
) x
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PROJECT_OWNER'
  AND NOT EXISTS (
      SELECT 1
      FROM collab_role_permissions rp
      WHERE rp.project_id = r.project_id
        AND rp.role_id = r.id
        AND rp.module_code = x.module_code
        AND rp.action_code = x.action_code
  );

DELETE rp
FROM collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'EXTERNAL_PARTICIPANT'
  AND rp.module_code IN ('FILE', 'BIM');
