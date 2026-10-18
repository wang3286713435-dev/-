package com.zhuoyu.delivery.visualization.revision;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RevisionPreviewSourceRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RevisionPreviewSourceRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<RevisionSourceState> findCurrentState(Long projectId, Long fileId) {
        return jdbcTemplate.query("""
            SELECT f.project_id,
                   f.id AS file_id,
                   f.current_revision_id,
                   r.id AS revision_id,
                   r.status AS revision_status,
                   r.checksum AS revision_checksum,
                   ro.object_version_id,
                   ov.storage_object_id,
                   ov.storage_state,
                   ov.deleted AS object_version_deleted,
                   so.deleted AS storage_object_deleted,
                   COALESCE(ov.checksum, so.checksum) AS object_checksum,
                   COALESCE(ov.content_type, so.content_type) AS content_type,
                   COALESCE(ov.size_bytes, so.size_bytes) AS size_bytes,
                   COALESCE(ov.last_verified_at, so.last_verified_at) AS last_verified_at
            FROM data_file_resources f
            LEFT JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = f.current_revision_id
            LEFT JOIN data_file_revision_objects ro
              ON ro.project_id = r.project_id
             AND ro.file_id = r.file_id
             AND ro.revision_id = r.id
             AND ro.current_read = 1
             AND ro.retired_at IS NULL
            LEFT JOIN data_file_object_versions ov
              ON ov.file_id = f.id
             AND ov.id = ro.object_version_id
            LEFT JOIN data_storage_objects so
              ON so.id = ov.storage_object_id
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), RevisionPreviewSourceRepository::map).stream().findFirst();
    }

    public Optional<RevisionSourceState> findFixedState(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        return jdbcTemplate.query("""
            SELECT f.project_id,
                   f.id AS file_id,
                   f.current_revision_id,
                   r.id AS revision_id,
                   r.status AS revision_status,
                   r.checksum AS revision_checksum,
                   ro.object_version_id,
                   ov.storage_object_id,
                   ov.storage_state,
                   ov.deleted AS object_version_deleted,
                   so.deleted AS storage_object_deleted,
                   COALESCE(ov.checksum, so.checksum) AS object_checksum,
                   COALESCE(ov.content_type, so.content_type) AS content_type,
                   COALESCE(ov.size_bytes, so.size_bytes) AS size_bytes,
                   COALESCE(ov.last_verified_at, so.last_verified_at) AS last_verified_at
            FROM data_file_resources f
            JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = :revisionId
            JOIN data_file_revision_objects ro
              ON ro.project_id = r.project_id
             AND ro.file_id = r.file_id
             AND ro.revision_id = r.id
             AND ro.object_version_id = :objectVersionId
            JOIN data_file_object_versions ov
              ON ov.file_id = f.id
             AND ov.id = ro.object_version_id
            JOIN data_storage_objects so
              ON so.id = ov.storage_object_id
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId)
            .addValue("objectVersionId", objectVersionId),
            RevisionPreviewSourceRepository::map).stream().findFirst();
    }

    private static RevisionSourceState map(ResultSet rs, int rowNum) throws SQLException {
        Long currentRevisionId = nullableLong(rs, "current_revision_id");
        Long revisionId = nullableLong(rs, "revision_id");
        Long objectVersionId = nullableLong(rs, "object_version_id");
        Long storageObjectId = nullableLong(rs, "storage_object_id");
        return new RevisionSourceState(
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            revisionId == null ? currentRevisionId : revisionId,
            rs.getString("revision_status"),
            rs.getString("revision_checksum"),
            objectVersionId,
            storageObjectId,
            rs.getString("storage_state"),
            nullableBoolean(rs, "object_version_deleted"),
            nullableBoolean(rs, "storage_object_deleted"),
            rs.getString("object_checksum"),
            rs.getString("content_type"),
            nullableLong(rs, "size_bytes"),
            instant(rs, "last_verified_at")
        );
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static boolean nullableBoolean(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return !rs.wasNull() && value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record RevisionSourceState(
        Long projectId,
        Long fileId,
        Long revisionId,
        String revisionStatus,
        String revisionChecksum,
        Long objectVersionId,
        Long storageObjectId,
        String storageState,
        boolean objectVersionDeleted,
        boolean storageObjectDeleted,
        String objectChecksum,
        String contentType,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }
}
