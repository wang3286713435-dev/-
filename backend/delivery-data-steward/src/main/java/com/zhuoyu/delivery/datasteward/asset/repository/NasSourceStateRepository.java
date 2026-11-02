package com.zhuoyu.delivery.datasteward.asset.repository;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.time.Instant;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class NasSourceStateRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public NasSourceStateRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int recordObjectificationScanObservation(
        Long scanTaskId,
        Long fileId,
        Long projectId,
        long observedSizeBytes,
        long observedMtimeMillis,
        boolean readable,
        boolean stable
    ) {
        if (scanTaskId == null || fileId == null || projectId == null) {
            return 0;
        }
        return jdbcTemplate.update("""
            INSERT INTO data_objectification_scan_observations (
                file_id, project_id, scan_task_id, observed_size_bytes,
                observed_mtime_millis, readable, stable, complete_mapping_scan,
                source_state_gate_applied, observed_at
            )
            SELECT f.id, f.project_id, :scanTaskId, :observedSizeBytes,
                   :observedMtimeMillis, :readable, :stable, 0, 0, CURRENT_TIMESTAMP
            FROM data_file_resources f
            WHERE f.id = :fileId
              AND f.project_id = :projectId
              AND f.deleted = 0
            ON DUPLICATE KEY UPDATE
                project_id = VALUES(project_id),
                scan_task_id = VALUES(scan_task_id),
                observed_size_bytes = VALUES(observed_size_bytes),
                observed_mtime_millis = VALUES(observed_mtime_millis),
                readable = VALUES(readable),
                stable = VALUES(stable),
                complete_mapping_scan = 0,
                source_state_gate_applied = 0,
                observed_at = CURRENT_TIMESTAMP
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scanTaskId)
            .addValue("fileId", fileId)
            .addValue("projectId", projectId)
            .addValue("observedSizeBytes", Math.max(0L, observedSizeBytes))
            .addValue("observedMtimeMillis", Math.max(0L, observedMtimeMillis))
            .addValue("readable", readable ? 1 : 0)
            .addValue("stable", stable ? 1 : 0));
    }

    public int confirmObjectificationScanEvidence(Long scanTaskId) {
        if (scanTaskId == null) {
            return 0;
        }
        return jdbcTemplate.update("""
            UPDATE data_objectification_scan_observations observation
            SET observation.complete_mapping_scan = 1,
                observation.source_state_gate_applied = 1
            WHERE observation.scan_task_id = :scanTaskId
              AND EXISTS (
                  SELECT 1
                  FROM data_asset_scan_tasks task
                  WHERE task.id = observation.scan_task_id
                    AND task.deleted = 0
                    AND task.status = 'SUCCEEDED'
                    AND task.`recursive` = 1
                    AND task.cancel_requested = 0
                    AND task.failed_count = 0
                    AND task.completed_at IS NOT NULL
                    AND JSON_UNQUOTE(JSON_EXTRACT(
                        task.scan_report_json, '$.sourceStateGateApplied')) = 'true'
              )
            """, new MapSqlParameterSource("scanTaskId", scanTaskId));
    }

    @org.springframework.transaction.annotation.Transactional
    public int recordSuccessfulMappingScan(
        PathMappingResponse mapping,
        Instant seenCutoff,
        Long operatorId
    ) {
        new com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence(jdbcTemplate)
            .requireLegacyAdmission(mapping.projectId());
        int updated = jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET source_state = CASE
                    WHEN missing_count + 1 >= 3 THEN 'SOURCE_MISSING_CONFIRMED'
                    ELSE 'SOURCE_MISSING_PENDING'
                END,
                missing_count = missing_count + 1,
                content_state = 'SOURCE_BLOCKED',
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND mapping_id = :mappingId
              AND deleted = 0
              AND (last_seen_at IS NULL OR last_seen_at < :seenCutoff)
              AND source_state NOT IN ('SOURCE_RELOCATED_CANDIDATE', 'SOURCE_RETIRED')
            """, new MapSqlParameterSource()
            .addValue("mappingId", mapping.id())
            .addValue("projectId", mapping.projectId())
            .addValue("seenCutoff", seenCutoff)
            .addValue("operatorId", operatorId));
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            JOIN data_file_source_bindings binding
              ON binding.file_id = file.id
             AND binding.project_id = file.project_id
             AND binding.deleted = 0
            SET file.source_state = binding.source_state,
                file.source_missing_count = binding.missing_count,
                file.source_state_updated_at = CURRENT_TIMESTAMP,
                file.updated_by = :operatorId
            WHERE binding.mapping_id = :mappingId
              AND file.project_id = :projectId
              AND file.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("mappingId", mapping.id())
            .addValue("projectId", mapping.projectId())
            .addValue("operatorId", operatorId));
        return updated;
    }

}
