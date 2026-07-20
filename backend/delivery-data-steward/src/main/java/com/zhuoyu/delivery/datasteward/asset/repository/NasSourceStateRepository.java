package com.zhuoyu.delivery.datasteward.asset.repository;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.io.File;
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

    public int recordSeen(Long projectId, String storageKey, boolean readable, Long operatorId) {
        if (projectId == null || storageKey == null || storageKey.isBlank()) {
            return 0;
        }
        String sql = readable
            ? """
                UPDATE data_file_resources
                SET last_verified_at = CURRENT_TIMESTAMP,
                    source_state = 'SOURCE_ACTIVE',
                    source_missing_count = 0,
                    source_state_updated_at = CURRENT_TIMESTAMP,
                    updated_by = :operatorId
                WHERE project_id = :projectId
                  AND storage_key = :storageKey
                  AND deleted = 0
                """
            : """
                UPDATE data_file_resources
                SET source_state = 'SOURCE_UNREADABLE',
                    source_missing_count = 0,
                    source_state_updated_at = CURRENT_TIMESTAMP,
                    updated_by = :operatorId
                WHERE project_id = :projectId
                  AND storage_key = :storageKey
                  AND deleted = 0
                """;
        return jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("storageKey", storageKey)
            .addValue("operatorId", operatorId));
    }

    public int recordObjectificationScanObservation(
        Long scanTaskId,
        Long projectId,
        String storageKey,
        long observedSizeBytes,
        long observedMtimeMillis,
        boolean readable,
        boolean stable
    ) {
        if (scanTaskId == null || projectId == null || storageKey == null || storageKey.isBlank()) {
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
            WHERE f.project_id = :projectId
              AND f.storage_key = :storageKey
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
            .addValue("projectId", projectId)
            .addValue("storageKey", storageKey)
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

    public int recordSuccessfulMappingScan(
        PathMappingResponse mapping,
        Instant seenCutoff,
        Long operatorId
    ) {
        String root = stripTrailingSeparators(mapping.nasPath());
        String prefix = root + File.separator;
        return jdbcTemplate.update("""
            UPDATE data_file_resources
            SET source_state = CASE
                    WHEN source_missing_count + 1 >= 3 THEN 'SOURCE_MISSING_CONFIRMED'
                    ELSE 'SOURCE_MISSING_PENDING'
                END,
                source_missing_count = source_missing_count + 1,
                source_state_updated_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND UPPER(COALESCE(storage_provider, 'NAS')) = 'NAS'
              AND (storage_key = :rootPath
                   OR LEFT(storage_key, CHAR_LENGTH(:pathPrefix)) = :pathPrefix)
              AND (source_state_updated_at IS NULL OR source_state_updated_at < :seenCutoff)
              AND source_state NOT IN ('SOURCE_RELOCATED_CANDIDATE', 'SOURCE_RETIRED')
            """, new MapSqlParameterSource()
            .addValue("projectId", mapping.projectId())
            .addValue("rootPath", root)
            .addValue("pathPrefix", prefix)
            .addValue("seenCutoff", seenCutoff)
            .addValue("operatorId", operatorId));
    }

    private String stripTrailingSeparators(String value) {
        String normalized = value == null ? "" : value;
        while (normalized.length() > 1
            && (normalized.endsWith("/") || normalized.endsWith("\\"))) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
