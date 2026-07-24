package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class StagedUploadRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public StagedUploadRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public UploadSession findSession(String sessionId) {
        return querySession(sessionId, false).stream().findFirst().orElse(null);
    }

    public UploadSession lockSession(String sessionId) {
        return querySession(sessionId, true).stream().findFirst().orElse(null);
    }

    public StagingObject requireStagingObject(Long storageObjectId) {
        List<StagingObject> rows = jdbcTemplate.query("""
            SELECT id, checksum, content_type, size_bytes, storage_state, deleted
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND source_provider = 'STAGED_UPLOAD'
            LIMIT 1
            """, new MapSqlParameterSource("storageObjectId", storageObjectId),
            (rs, rowNum) -> new StagingObject(
                rs.getLong("id"),
                rs.getString("checksum"),
                rs.getString("content_type"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("storage_state"),
                rs.getBoolean("deleted")
            ));
        return rows.stream().findFirst()
            .orElseThrow(() -> new BusinessException("STAGED_UPLOAD_OBJECT_NOT_FOUND",
                "暂存对象不存在", HttpStatus.NOT_FOUND));
    }

    @Transactional
    public Long ensureObjectVersion(Long fileId, StagingObject object, Long userId) {
        List<Long> existing = jdbcTemplate.query("""
            SELECT id
            FROM data_file_object_versions
            WHERE file_id = :fileId
              AND storage_object_id = :storageObjectId
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("storageObjectId", object.id()), (rs, rowNum) -> rs.getLong("id"));
        if (!existing.isEmpty()) {
            markSourceBindingPlatformPrimary(fileId, object.checksum(), userId);
            return existing.getFirst();
        }
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET active = 0, updated_by = :userId
            WHERE file_id = :fileId AND active = 1 AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("userId", userId));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, content_type, size_bytes,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :storageObjectId, NULL, 1,
                'OBJECT_STORED', 'COMPLETED', :checksum, :contentType, :sizeBytes,
                CURRENT_TIMESTAMP, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("storageObjectId", object.id())
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("userId", userId), keyHolder);
        Long objectVersionId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        markSourceBindingPlatformPrimary(fileId, object.checksum(), userId);
        return objectVersionId;
    }

    private void markSourceBindingPlatformPrimary(
        Long fileId,
        String objectChecksum,
        Long userId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET authority_mode = 'PLATFORM_PRIMARY',
                content_state = 'IN_SYNC',
                objectified_size_bytes = size_bytes,
                objectified_source_mtime_millis = source_mtime_millis,
                objectified_checksum = :objectChecksum,
                row_version = row_version + 1,
                updated_by = :userId
            WHERE file_id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("objectChecksum", objectChecksum)
            .addValue("userId", userId));
    }

    public void markObjectVersionLabel(Long objectVersionId, String versionLabel, Long userId) {
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET version_no = :versionLabel, updated_by = :userId
            WHERE id = :objectVersionId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("objectVersionId", objectVersionId)
            .addValue("versionLabel", versionLabel)
            .addValue("userId", userId));
    }

    public void markFinalized(String sessionId, Instant finalizedAt) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET status = 'FINALIZED', finalized_at = :finalizedAt
            WHERE id = :sessionId AND status = 'UPLOADED'
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("finalizedAt", Timestamp.from(finalizedAt)));
        if (updated != 1) {
            throw new BusinessException("STAGED_UPLOAD_FINALIZE_STATE_CONFLICT",
                "上传会话状态已变化", HttpStatus.CONFLICT);
        }
    }

    public FinalizedUpload findFinalized(String sessionId, Long fileId) {
        List<FinalizedUpload> rows = jdbcTemplate.query("""
            SELECT s.id AS session_id, r.id AS revision_id, ov.id AS object_version_id,
                   r.version_label, r.checksum, r.status
            FROM collab_model_upload_sessions s
            JOIN data_file_revisions r
              ON r.source_upload_session_id = s.id
             AND r.file_id = :fileId
            JOIN data_file_revision_objects ro
              ON ro.revision_id = r.id
             AND ro.file_id = r.file_id
            JOIN data_file_object_versions ov
              ON ov.id = ro.object_version_id
             AND ov.storage_object_id = s.staging_object_id
            WHERE s.id = :sessionId
              AND s.status = 'FINALIZED'
            ORDER BY ro.id
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("fileId", fileId), (rs, rowNum) -> new FinalizedUpload(
                rs.getString("session_id"),
                rs.getLong("revision_id"),
                rs.getLong("object_version_id"),
                rs.getString("version_label"),
                rs.getString("checksum"),
                rs.getString("status")
            ));
        return rows.stream().findFirst().orElse(null);
    }

    public CleanupObject requireCleanupObject(Long storageObjectId) {
        List<CleanupObject> rows = jdbcTemplate.query("""
            SELECT id, provider, bucket, object_key, etag, checksum, content_type,
                   size_bytes, source_uri_digest, last_verified_at, storage_state, deleted
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND source_provider = 'STAGED_UPLOAD'
            LIMIT 1
            """, new MapSqlParameterSource("storageObjectId", storageObjectId),
            (rs, rowNum) -> new CleanupObject(
                rs.getLong("id"),
                rs.getString("provider"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("etag"),
                rs.getString("checksum"),
                rs.getString("content_type"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("source_uri_digest"),
                toInstant(rs.getTimestamp("last_verified_at")),
                rs.getString("storage_state"),
                rs.getBoolean("deleted")
            ));
        return rows.stream().findFirst()
            .orElseThrow(() -> new BusinessException("STAGED_UPLOAD_OBJECT_NOT_FOUND",
                "暂存对象不存在", HttpStatus.NOT_FOUND));
    }

    public boolean hasObjectVersion(Long storageObjectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_object_versions
            WHERE storage_object_id = :storageObjectId AND deleted = 0
            """, new MapSqlParameterSource("storageObjectId", storageObjectId), Integer.class);
        return count != null && count > 0;
    }

    public void markCleanupFailed(Long storageObjectId, Instant attemptedAt) {
        jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET storage_state = 'DELETE_FAILED',
                migration_status = 'CLEANUP_RETRY',
                last_verified_at = :attemptedAt
            WHERE id = :storageObjectId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("attemptedAt", Timestamp.from(attemptedAt)));
    }

    @Transactional
    public void completeCleanup(String sessionId, Long storageObjectId, Instant cleanedAt) {
        int detached = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET staging_object_id = NULL, updated_at = :cleanedAt
            WHERE id = :sessionId
              AND staging_object_id = :storageObjectId
              AND status IN ('ABORTED', 'EXPIRED')
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("cleanedAt", Timestamp.from(cleanedAt)));
        if (detached != 1) {
            throw new BusinessException("STAGED_UPLOAD_CLEANUP_STATE_CONFLICT",
                "暂存清理状态已变化", HttpStatus.CONFLICT);
        }
        jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET deleted = 1,
                delete_token = id,
                storage_state = 'DELETED',
                migration_status = 'CLEANED',
                updated_by = NULL,
                updated_at = :cleanedAt
            WHERE id = :storageObjectId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("cleanedAt", Timestamp.from(cleanedAt)));
    }

    @Transactional
    public Long recordUploaded(
        UploadSession expected,
        StorageService.ObjectWriteResult object,
        Instant uploadedAt
    ) {
        UploadSession current = querySession(expected.id(), true).stream().findFirst()
            .orElseThrow(() -> new BusinessException("STAGED_UPLOAD_SESSION_NOT_FOUND",
                "上传会话不存在", HttpStatus.NOT_FOUND));
        if (!"PREPARED".equals(current.status()) || current.stagingObjectId() != null) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_PREPARED",
                "上传会话已被处理", HttpStatus.CONFLICT);
        }
        if (!current.expiresAt().isAfter(uploadedAt)) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_EXPIRED",
                "上传会话已过期", HttpStatus.GONE);
        }
        if (!sameRequest(current, expected)) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_CHANGED",
                "上传会话已发生变化", HttpStatus.CONFLICT);
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, storage_state, migration_status,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :provider, :bucket, :objectKey, :etag, :checksum, :contentType, :sizeBytes,
                'STAGED_UPLOAD', :sourceUriDigest, 'OBJECT_STORED', 'STAGED',
                :verifiedAt, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("provider", object.provider())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey())
            .addValue("etag", object.etag())
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("sourceUriDigest", object.sourceUriDigest())
            .addValue("verifiedAt", Timestamp.from(object.verifiedAt()))
            .addValue("userId", current.userId()), keyHolder);
        Long storageObjectId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        int updated = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET staging_object_id = :storageObjectId,
                status = 'UPLOADED',
                uploaded_at = :uploadedAt
            WHERE id = :sessionId
              AND status = 'PREPARED'
              AND staging_object_id IS NULL
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("uploadedAt", Timestamp.from(uploadedAt))
            .addValue("sessionId", current.id()));
        if (updated != 1) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_PREPARED",
                "上传会话已被处理", HttpStatus.CONFLICT);
        }
        return storageObjectId;
    }

    private List<UploadSession> querySession(String sessionId, boolean forUpdate) {
        String sql = """
            SELECT id, project_id, user_id, request_digest, declared_name,
                   declared_content_type, declared_size_bytes, client_checksum,
                   staging_object_id, status, expires_at, uploaded_at, finalized_at
            FROM collab_model_upload_sessions
            WHERE id = :sessionId
            """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbcTemplate.query(sql, new MapSqlParameterSource("sessionId", sessionId),
            (rs, rowNum) -> new UploadSession(
                rs.getString("id"),
                rs.getLong("project_id"),
                rs.getLong("user_id"),
                rs.getString("request_digest"),
                rs.getString("declared_name"),
                rs.getString("declared_content_type"),
                rs.getLong("declared_size_bytes"),
                rs.getString("client_checksum"),
                rs.getObject("staging_object_id", Long.class),
                rs.getString("status"),
                rs.getTimestamp("expires_at").toInstant(),
                toInstant(rs.getTimestamp("uploaded_at")),
                toInstant(rs.getTimestamp("finalized_at"))
            ));
    }

    private static boolean sameRequest(UploadSession left, UploadSession right) {
        return Objects.equals(left.projectId(), right.projectId())
            && Objects.equals(left.userId(), right.userId())
            && Objects.equals(left.requestDigest(), right.requestDigest())
            && Objects.equals(left.declaredName(), right.declaredName())
            && Objects.equals(left.declaredContentType(), right.declaredContentType())
            && left.declaredSizeBytes() == right.declaredSizeBytes()
            && Objects.equals(left.clientChecksum(), right.clientChecksum());
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record UploadSession(
        String id,
        Long projectId,
        Long userId,
        String requestDigest,
        String declaredName,
        String declaredContentType,
        long declaredSizeBytes,
        String clientChecksum,
        Long stagingObjectId,
        String status,
        Instant expiresAt,
        Instant uploadedAt,
        Instant finalizedAt
    ) {
    }

    public record StagingObject(
        Long id,
        String checksum,
        String contentType,
        Long sizeBytes,
        String storageState,
        boolean deleted
    ) {
    }

    public record FinalizedUpload(
        String sessionId,
        Long revisionId,
        Long objectVersionId,
        String versionLabel,
        String checksum,
        String status
    ) {
    }

    public record CleanupObject(
        Long id,
        String provider,
        String bucket,
        String objectKey,
        String etag,
        String checksum,
        String contentType,
        Long sizeBytes,
        String sourceUriDigest,
        Instant verifiedAt,
        String storageState,
        boolean deleted
    ) {
        public StorageService.ObjectWriteResult asWriteResult() {
            return new StorageService.ObjectWriteResult(
                provider, bucket, objectKey, etag, checksum, contentType, sizeBytes,
                sourceUriDigest, verifiedAt);
        }
    }
}
