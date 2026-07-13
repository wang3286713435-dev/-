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
