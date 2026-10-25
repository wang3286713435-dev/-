-- Frozen pre-optimization V106 reference from adopted recovery 07705ab.
SELECT STRAIGHT_JOIN f.project_id,
       COUNT(1) AS row_count,
       MIN(
           CASE
               WHEN EXISTS (
                   SELECT 1
                   FROM data_file_access_tickets access_ticket
                   WHERE access_ticket.file_id = f.id
                     AND access_ticket.project_id = f.project_id
                     AND access_ticket.created_at >= TIMESTAMPADD(DAY, -7, CURRENT_TIMESTAMP)
               ) THEN 1
               WHEN LOWER(SUBSTRING_INDEX(f.original_name, '.', -1))
                    IN ('ifc', 'rvt', 'glb', 'gltf', 'obj', 'fbx', 'stl') THEN 2
               WHEN LOWER(SUBSTRING_INDEX(f.original_name, '.', -1))
                    IN ('dwg', 'pdf') THEN 3
               WHEN f.updated_at >= TIMESTAMPADD(DAY, -7, CURRENT_TIMESTAMP) THEN 4
               ELSE 5
           END
       ) AS priority_rank
FROM data_file_source_bindings binding FORCE INDEX (idx_file_source_binding_stability)
JOIN (
    SELECT DISTINCT project_id
    FROM core_user_project_roles
    WHERE user_id = :userId
      AND deleted = 0
) upr ON upr.project_id = binding.project_id
JOIN core_projects p ON p.id = binding.project_id AND p.deleted = 0
JOIN data_file_resources f
  ON f.id = binding.file_id
 AND f.project_id = binding.project_id
 AND f.deleted = 0
JOIN data_asset_project_path_mappings mapping
  ON mapping.id = binding.mapping_id
 AND mapping.project_id = binding.project_id
 AND mapping.deleted = 0
 AND mapping.enabled = 1
JOIN data_objectification_scan_observations observation
  ON observation.file_id = f.id
 AND observation.project_id = f.project_id
 AND observation.readable = 1
 AND observation.stable = 1
 AND observation.observed_size_bytes = binding.size_bytes
 AND observation.complete_mapping_scan = 1
 AND observation.source_state_gate_applied = 1
JOIN data_asset_scan_tasks evidence_task
  ON evidence_task.id = observation.scan_task_id
 AND evidence_task.deleted = 0
 AND evidence_task.status = 'SUCCEEDED'
 AND evidence_task.`recursive` = 1
 AND evidence_task.cancel_requested = 0
 AND evidence_task.failed_count = 0
 AND evidence_task.completed_at IS NOT NULL
 AND JSON_UNQUOTE(JSON_EXTRACT(
     evidence_task.scan_report_json, '$.sourceStateGateApplied')) = 'true'
LEFT JOIN data_file_object_versions object_version
  ON object_version.file_id = f.id
 AND object_version.active = 1
 AND object_version.deleted = 0
WHERE binding.deleted = 0
  AND COALESCE(UPPER(p.status), 'ACTIVE') NOT IN ('ARCHIVED', 'DELETED')
  AND COALESCE(UPPER(p.asset_status), 'ACTIVE') NOT IN ('ARCHIVED', 'DELETED')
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
  AND COALESCE(binding.size_bytes, 0) BETWEEN 0 AND :maxFileSizeBytes
  AND NOT EXISTS (
      SELECT 1 FROM data_object_migration_tasks migration
      WHERE migration.file_id = f.id AND migration.deleted = 0
        AND migration.migration_status IN ('PENDING', 'RUNNING', 'FAILED')
  )
  AND NOT EXISTS (
      SELECT 1
      FROM data_objectification_job_items queue_item
      JOIN data_objectification_jobs queue_job ON queue_job.id = queue_item.job_id
      WHERE queue_item.file_id = f.id
        AND queue_item.deleted = 0 AND queue_job.deleted = 0
        AND (queue_item.item_status IN ('PENDING', 'RUNNING', 'RETRY_WAIT', 'FAILED')
             OR queue_item.retry_disposition = 'GOVERNANCE_REQUIRED')
  )
  AND NOT EXISTS (
      SELECT 1 FROM data_storage_reconciliation_items governance
      WHERE governance.deleted = 0
        AND governance.match_status = 'AMBIGUOUS'
        AND (governance.source_file_id = f.id OR governance.candidate_file_id = f.id)
  )
GROUP BY f.project_id
