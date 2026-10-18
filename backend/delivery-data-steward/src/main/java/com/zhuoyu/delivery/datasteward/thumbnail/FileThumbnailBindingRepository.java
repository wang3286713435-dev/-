package com.zhuoyu.delivery.datasteward.thumbnail;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class FileThumbnailBindingRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthoritativeFileThumbnailResolver resolver;

    public FileThumbnailBindingRepository(
        NamedParameterJdbcTemplate jdbc,
        AuthoritativeFileThumbnailResolver resolver
    ) {
        this.jdbc = jdbc;
        this.resolver = resolver;
    }

    public BindingRow replaceCurrent(FileThumbnailTarget expected) {
        lockCurrentRevision(expected);
        FileThumbnailTarget current = resolver.findCurrent(
            expected.projectId(), expected.fileId(), expected.revisionId()
        ).orElseThrow(FileThumbnailBindingRepository::versionChanged);
        if (!sameTarget(expected, current)) {
            throw versionChanged();
        }

        List<BindingRow> existing = jdbc.query("""
            SELECT id, project_id, file_id, revision_id, source_object_version_id,
                   thumbnail_storage_object_id, source_type, source_reference_id,
                   content_type, checksum, size_bytes, width_px, height_px,
                   current_token, row_version, updated_at
            FROM data_file_thumbnail_bindings
            WHERE project_id = :projectId
              AND file_id = :fileId
              AND revision_id = :revisionId
              AND current_token = 0
              AND status = 'READY'
            FOR UPDATE
            """, scope(expected), (rs, rowNum) -> mapBinding(rs));
        if (!existing.isEmpty() && sameBinding(existing.getFirst(), current)) {
            return existing.getFirst();
        }
        if (!existing.isEmpty()) {
            jdbc.update("""
                UPDATE data_file_thumbnail_bindings
                SET status = 'SUPERSEDED',
                    current_token = NULL,
                    row_version = row_version + 1,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                  AND current_token = 0
                  AND status = 'READY'
                """, Map.of("id", existing.getFirst().id()));
        }

        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("projectId", current.projectId())
            .addValue("fileId", current.fileId())
            .addValue("revisionId", current.revisionId())
            .addValue("sourceObjectVersionId", current.sourceObjectVersionId())
            .addValue("thumbnailStorageObjectId", current.thumbnailStorageObjectId())
            .addValue("sourceType", current.source().name())
            .addValue("sourceReferenceId", current.sourceReferenceId())
            .addValue("contentType", current.contentType())
            .addValue("checksum", current.checksum())
            .addValue("sizeBytes", current.sizeBytes())
            .addValue("width", current.width())
            .addValue("height", current.height());
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO data_file_thumbnail_bindings (
                project_id, file_id, revision_id, source_object_version_id,
                thumbnail_storage_object_id, source_type, source_reference_id,
                status, content_type, checksum, size_bytes, width_px, height_px,
                current_token, row_version
            ) VALUES (
                :projectId, :fileId, :revisionId, :sourceObjectVersionId,
                :thumbnailStorageObjectId, :sourceType, :sourceReferenceId,
                'READY', :contentType, :checksum, :sizeBytes, :width, :height,
                0, 0
            )
            """, params, keys, new String[] {"id"});
        Number id = keys.getKey();
        if (id == null) {
            throw versionChanged();
        }
        return findReady(id.longValue()).orElseThrow(
            FileThumbnailBindingRepository::versionChanged
        );
    }

    public java.util.Optional<BindingRow> findReady(Long id) {
        if (id == null || id <= 0) {
            return java.util.Optional.empty();
        }
        return jdbc.query("""
            SELECT id, project_id, file_id, revision_id, source_object_version_id,
                   thumbnail_storage_object_id, source_type, source_reference_id,
                   content_type, checksum, size_bytes, width_px, height_px,
                   current_token, row_version, updated_at
            FROM data_file_thumbnail_bindings
            WHERE id = :id
              AND current_token = 0
              AND status = 'READY'
            """, Map.of("id", id), (rs, rowNum) -> mapBinding(rs))
            .stream().findFirst();
    }

    private void lockCurrentRevision(FileThumbnailTarget expected) {
        List<Long> rows = jdbc.query("""
            SELECT revision.id
            FROM data_file_resources file
            JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
             AND revision.id = file.current_revision_id
             AND revision.status = 'READY'
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND revision.id = :revisionId
              AND file.deleted = 0
              AND file.delete_token = 0
            FOR UPDATE
            """, scope(expected), (rs, rowNum) -> rs.getLong(1));
        if (rows.size() != 1) {
            throw versionChanged();
        }
    }

    private static Map<String, Object> scope(FileThumbnailTarget target) {
        return Map.of(
            "projectId", target.projectId(),
            "fileId", target.fileId(),
            "revisionId", target.revisionId()
        );
    }

    static boolean sameTarget(FileThumbnailTarget left, FileThumbnailTarget right) {
        return left != null && right != null
            && Objects.equals(left.projectId(), right.projectId())
            && Objects.equals(left.fileId(), right.fileId())
            && Objects.equals(left.revisionId(), right.revisionId())
            && Objects.equals(left.sourceObjectVersionId(), right.sourceObjectVersionId())
            && Objects.equals(
                left.thumbnailStorageObjectId(), right.thumbnailStorageObjectId()
            )
            && left.source() == right.source()
            && Objects.equals(left.sourceReferenceId(), right.sourceReferenceId())
            && Objects.equals(left.contentType(), right.contentType())
            && sameChecksum(left.checksum(), right.checksum())
            && Objects.equals(left.sizeBytes(), right.sizeBytes());
    }

    private static boolean sameBinding(BindingRow binding, FileThumbnailTarget target) {
        return Objects.equals(binding.projectId(), target.projectId())
            && Objects.equals(binding.fileId(), target.fileId())
            && Objects.equals(binding.revisionId(), target.revisionId())
            && Objects.equals(binding.sourceObjectVersionId(), target.sourceObjectVersionId())
            && Objects.equals(
                binding.thumbnailStorageObjectId(), target.thumbnailStorageObjectId()
            )
            && Objects.equals(binding.sourceType(), target.source().name())
            && Objects.equals(binding.sourceReferenceId(), target.sourceReferenceId())
            && Objects.equals(binding.contentType(), target.contentType())
            && sameChecksum(binding.checksum(), target.checksum())
            && Objects.equals(binding.sizeBytes(), target.sizeBytes());
    }

    private static boolean sameChecksum(String left, String right) {
        return left != null && right != null
            && normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String normalizeChecksum(String value) {
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.startsWith("sha256:")
            ? normalized.substring("sha256:".length())
            : normalized;
    }

    private static BindingRow mapBinding(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        Number width = (Number) rs.getObject("width_px");
        Number height = (Number) rs.getObject("height_px");
        return new BindingRow(
            rs.getLong("id"), rs.getLong("project_id"), rs.getLong("file_id"),
            rs.getLong("revision_id"), rs.getLong("source_object_version_id"),
            rs.getLong("thumbnail_storage_object_id"), rs.getString("source_type"),
            rs.getLong("source_reference_id"), rs.getString("content_type"),
            rs.getString("checksum"), rs.getLong("size_bytes"),
            width == null ? null : width.intValue(),
            height == null ? null : height.intValue(),
            rs.getLong("current_token"), rs.getLong("row_version"),
            updatedAt == null ? null : updatedAt.toInstant()
        );
    }

    static BusinessException versionChanged() {
        return new BusinessException(
            "FILE_THUMBNAIL_VERSION_CHANGED",
            "文件版本或缩略图状态已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    public record BindingRow(
        Long id,
        Long projectId,
        Long fileId,
        Long revisionId,
        Long sourceObjectVersionId,
        Long thumbnailStorageObjectId,
        String sourceType,
        Long sourceReferenceId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Integer width,
        Integer height,
        long currentToken,
        long rowVersion,
        Instant updatedAt
    ) {
    }
}
