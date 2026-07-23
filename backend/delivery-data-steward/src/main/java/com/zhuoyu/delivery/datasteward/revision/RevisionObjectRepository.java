package com.zhuoyu.delivery.datasteward.revision;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class RevisionObjectRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RevisionObjectRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ObjectVersionRecord> findObjectVersion(Long fileId, Long objectVersionId) {
        return jdbcTemplate.query("""
            SELECT ov.id, ov.file_id, ov.checksum, ov.content_type, ov.size_bytes,
                   ov.storage_state, ov.active, ov.deleted, so.last_verified_at
            FROM data_file_object_versions ov
            JOIN data_storage_objects so ON so.id = ov.storage_object_id AND so.deleted = 0
            WHERE ov.file_id = :fileId AND ov.id = :objectVersionId
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("objectVersionId", objectVersionId), (rs, rowNum) -> new ObjectVersionRecord(
            rs.getLong("id"),
            rs.getLong("file_id"),
            rs.getString("checksum"),
            rs.getString("content_type"),
            rs.getObject("size_bytes", Long.class),
            rs.getString("storage_state"),
            rs.getBoolean("active"),
            rs.getBoolean("deleted"),
            rs.getTimestamp("last_verified_at") == null ? null : rs.getTimestamp("last_verified_at").toInstant()
        )).stream().findFirst();
    }

    public Optional<BindingRecord> findByObjectVersion(Long objectVersionId) {
        return queryBinding("ro.object_version_id = :objectVersionId",
            new MapSqlParameterSource("objectVersionId", objectVersionId)).stream().findFirst();
    }

    public Optional<BindingRecord> findCurrent(Long projectId, Long fileId, Long revisionId) {
        return queryBinding("""
            ro.project_id = :projectId AND ro.file_id = :fileId
            AND ro.revision_id = :revisionId AND ro.current_read = 1 AND ro.retired_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId)).stream().findFirst();
    }

    public Optional<BindingRecord> findForRevisionAndObject(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        return queryBinding("""
            ro.project_id = :projectId AND ro.file_id = :fileId
            AND ro.revision_id = :revisionId AND ro.object_version_id = :objectVersionId
            """, bindingParams(projectId, fileId, revisionId, objectVersionId)).stream().findFirst();
    }

    public Long insert(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        String bindingType,
        boolean currentRead,
        Long userId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id,
                binding_type, current_read, created_by
            ) VALUES (
                :projectId, :fileId, :revisionId, :objectVersionId,
                :bindingType, :currentRead, :userId
            )
            """, bindingParams(projectId, fileId, revisionId, objectVersionId)
            .addValue("bindingType", bindingType)
            .addValue("currentRead", currentRead ? 1 : 0)
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void retireCurrent(Long projectId, Long fileId, Long revisionId) {
        jdbcTemplate.update("""
            UPDATE data_file_revision_objects
            SET current_read = 0, retired_at = CURRENT_TIMESTAMP
            WHERE project_id = :projectId AND file_id = :fileId AND revision_id = :revisionId
              AND current_read = 1 AND retired_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId));
    }

    public void activate(Long bindingId) {
        jdbcTemplate.update("""
            UPDATE data_file_revision_objects
            SET current_read = 1, retired_at = NULL
            WHERE id = :bindingId
            """, new MapSqlParameterSource("bindingId", bindingId));
    }

    private List<BindingRecord> queryBinding(String predicate, MapSqlParameterSource parameters) {
        return jdbcTemplate.query("""
            SELECT ro.id, ro.project_id, ro.file_id, ro.revision_id, ro.object_version_id,
                   ro.binding_type, ro.current_read, ro.bound_at, ro.retired_at
            FROM data_file_revision_objects ro
            WHERE """ + " " + predicate + " LIMIT 1", parameters, (rs, rowNum) -> new BindingRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getLong("revision_id"),
            rs.getLong("object_version_id"),
            rs.getString("binding_type"),
            rs.getBoolean("current_read"),
            rs.getTimestamp("bound_at").toInstant(),
            rs.getTimestamp("retired_at") == null ? null : rs.getTimestamp("retired_at").toInstant()
        ));
    }

    private MapSqlParameterSource bindingParams(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId)
            .addValue("objectVersionId", objectVersionId);
    }

    public record ObjectVersionRecord(
        Long id,
        Long fileId,
        String checksum,
        String contentType,
        Long sizeBytes,
        String storageState,
        boolean active,
        boolean deleted,
        Instant lastVerifiedAt
    ) {
    }

    public record BindingRecord(
        Long id,
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        String bindingType,
        boolean currentRead,
        Instant boundAt,
        Instant retiredAt
    ) {
    }
}
