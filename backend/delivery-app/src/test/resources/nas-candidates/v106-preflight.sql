-- Frozen pre-optimization V106 reference from adopted recovery 07705ab.
SELECT EXISTS (
    SELECT 1
    FROM data_file_source_bindings binding
        FORCE INDEX (idx_file_source_binding_stability)
    JOIN (
        SELECT DISTINCT project_id
        FROM core_user_project_roles
        WHERE user_id = :userId
          AND deleted = 0
    ) upr ON upr.project_id = binding.project_id
    JOIN core_projects project
      ON project.id = binding.project_id
     AND project.deleted = 0
    LEFT JOIN data_file_object_versions object_version
      ON object_version.file_id = binding.file_id
     AND object_version.active = 1
     AND object_version.deleted = 0
    WHERE binding.deleted = 0
      AND COALESCE(UPPER(project.status), 'ACTIVE')
          NOT IN ('ARCHIVED', 'DELETED')
      AND COALESCE(UPPER(project.asset_status), 'ACTIVE')
          NOT IN ('ARCHIVED', 'DELETED')
      AND binding.source_state = 'SOURCE_ACTIVE'
      AND binding.authority_mode = 'NAS_SOURCE'
      AND binding.source_provider = 'NAS'
      AND binding.source_locator <> ''
      AND binding.stable_observation_count >= 2
      AND (
          (object_version.file_id IS NULL
              AND binding.content_state = 'NEW_CONTENT_READY')
          OR binding.content_state = 'CONTENT_CHANGE_READY'
          OR object_version.storage_state = 'OBJECT_REPAIR_REQUIRED'
      )
      AND COALESCE(binding.size_bytes, 0)
          BETWEEN 0 AND :maxFileSizeBytes
    LIMIT 1
)
