package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.assetaccess.application.LegacyAssetSnapshotGateway;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class LegacyAssetSnapshotGatewayAdapter implements LegacyAssetSnapshotGateway {

    private static final String CURRENT_OBJECT_SQL = """
        SELECT ov.id AS object_version_id,
               COALESCE(
                   NULLIF(TRIM(ov.checksum), ''),
                   NULLIF(TRIM(so.checksum), ''),
                   NULLIF(TRIM(f.checksum), '')
               ) AS checksum
        FROM data_file_resources f
        JOIN data_file_object_versions ov
          ON ov.file_id = f.id
         AND ov.active = 1
         AND ov.storage_state = 'OBJECT_STORED'
         AND ov.deleted = 0
         AND ov.delete_token = 0
        JOIN data_storage_objects so
          ON so.id = ov.storage_object_id
         AND so.storage_state = 'OBJECT_STORED'
         AND so.deleted = 0
         AND so.delete_token = 0
        WHERE f.project_id = :projectId
          AND f.id = :fileId
          AND f.deleted = 0
          AND f.delete_token = 0
        ORDER BY ov.id DESC
        LIMIT 2
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public LegacyAssetSnapshotGatewayAdapter(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public AssetAccessSession.LegacyTarget resolveCurrent(Long projectId, Long fileId) {
        if (!positive(projectId) || !positive(fileId)) {
            return null;
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            CURRENT_OBJECT_SQL,
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId)
        );
        if (rows.size() != 1) {
            return null;
        }
        Long objectVersionId = longValue(rows.getFirst().get("object_version_id"));
        String checksum = textValue(rows.getFirst().get("checksum"));
        if (!positive(objectVersionId) || checksum == null) {
            return null;
        }
        return new AssetAccessSession.LegacyTarget(projectId, fileId, objectVersionId, checksum);
    }

    private static boolean positive(Long value) {
        return value != null && value > 0;
    }

    private static Long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static String textValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
