package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class FieldUploadRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public FieldUploadRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Upload> find(Long projectId, Long userId, Long uploadId) {
        return queryUpload(projectId, userId, uploadId).stream().findFirst();
    }

    public int markScanning(Long projectId, Long userId, Long uploadId) {
        int updated = jdbcTemplate.update("""
            UPDATE mobile_file_upload_requests
            SET state = 'SCANNING',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :uploadId
              AND project_id = :projectId
              AND user_id = :userId
              AND state = 'UPLOADING'
              AND file_id IS NULL
            """, scope(projectId, userId, uploadId));
        return requireStateUpdate(updated, projectId, userId, uploadId);
    }

    public int recordDetectedContentType(
        Long projectId,
        Long userId,
        Long uploadId,
        String contentType
    ) {
        requireText(
            contentType,
            "FIELD_UPLOAD_DOCUMENT_TYPE_INVALID",
            "微信文件内容类型识别失败"
        );
        if (contentType.length() > 128) {
            throw invalid(
                "FIELD_UPLOAD_DOCUMENT_TYPE_INVALID",
                "微信文件内容类型识别失败"
            );
        }
        int updated = jdbcTemplate.update("""
            UPDATE mobile_file_upload_requests
            SET detected_content_type = :contentType,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :uploadId
              AND project_id = :projectId
              AND user_id = :userId
              AND state = 'SCANNING'
              AND file_id IS NULL
              AND EXISTS (
                  SELECT 1
                  FROM mobile_file_upload_batches batch
                  WHERE batch.id = mobile_file_upload_requests.batch_id
                    AND batch.project_id = mobile_file_upload_requests.project_id
                    AND batch.user_id = mobile_file_upload_requests.user_id
                    AND batch.kind = 'DOCUMENT'
              )
            """, scope(projectId, userId, uploadId)
            .addValue("contentType", contentType));
        return requireStateUpdate(updated, projectId, userId, uploadId);
    }

    public int markAvailable(
        Long projectId,
        Long userId,
        Long uploadId,
        Long fileId,
        String sha256
    ) {
        if (fileId == null || !isSha256(sha256)) {
            throw invalid(
                "FIELD_UPLOAD_AVAILABLE_METADATA_INVALID",
                "正式文件标识或内容摘要无效"
            );
        }
        int updated = jdbcTemplate.update("""
            UPDATE mobile_file_upload_requests
            SET state = 'AVAILABLE',
                file_id = :fileId,
                content_sha256 = :sha256,
                error_code = NULL,
                error_message = NULL,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :uploadId
              AND project_id = :projectId
              AND user_id = :userId
              AND state = 'SCANNING'
              AND file_id IS NULL
            """, scope(projectId, userId, uploadId)
            .addValue("fileId", fileId)
            .addValue("sha256", sha256));
        return requireStateUpdate(updated, projectId, userId, uploadId);
    }

    public int reject(
        Long projectId,
        Long userId,
        Long uploadId,
        UploadState expectedState,
        String code,
        String message
    ) {
        if (expectedState != UploadState.UPLOADING
            && expectedState != UploadState.SCANNING) {
            throw invalid(
                "FIELD_UPLOAD_REJECT_STATE_INVALID",
                "只有未完成的上传可以被拒绝"
            );
        }
        requireText(code, "FIELD_UPLOAD_REJECT_CODE_INVALID", "拒绝原因代码不能为空");
        requireText(message, "FIELD_UPLOAD_REJECT_MESSAGE_INVALID", "拒绝原因不能为空");
        if (code.length() > 64 || message.length() > 512) {
            throw invalid(
                "FIELD_UPLOAD_REJECT_REASON_INVALID",
                "拒绝原因超过账本允许长度"
            );
        }
        int updated = jdbcTemplate.update("""
            UPDATE mobile_file_upload_requests
            SET state = 'REJECTED',
                error_code = :code,
                error_message = :message,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :uploadId
              AND project_id = :projectId
              AND user_id = :userId
              AND state = :expectedState
              AND state IN ('UPLOADING', 'SCANNING')
              AND file_id IS NULL
            """, scope(projectId, userId, uploadId)
            .addValue("expectedState", expectedState.name())
            .addValue("code", code)
            .addValue("message", message));
        return requireStateUpdate(updated, projectId, userId, uploadId);
    }

    public Optional<Artifact> findArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role
    ) {
        List<Artifact> artifacts = queryArtifact(projectId, userId, uploadId, role);
        if (artifacts.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_ARTIFACT_CONFLICT",
                "上传对象角色存在多条账本记录"
            );
        }
        return artifacts.stream().findFirst();
    }

    @Transactional
    public Artifact planArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role,
        String bucket,
        String objectKey,
        String objectKeyDigest
    ) {
        if (role == null) {
            throw invalid("FIELD_UPLOAD_ARTIFACT_ROLE_INVALID", "上传对象角色不能为空");
        }
        requireText(bucket, "FIELD_UPLOAD_ARTIFACT_BUCKET_INVALID", "对象存储桶不能为空");
        requireText(objectKey, "FIELD_UPLOAD_ARTIFACT_KEY_INVALID", "对象键不能为空");
        if (bucket.length() > 255
            || objectKey.length() > 1024
            || !isSha256(objectKeyDigest)) {
            throw invalid(
                "FIELD_UPLOAD_ARTIFACT_METADATA_INVALID",
                "上传对象计划元数据无效"
            );
        }
        lockScopedUpload(projectId, userId, uploadId);
        Optional<Artifact> existing = findArtifact(projectId, userId, uploadId, role);
        if (existing.isPresent()) {
            Artifact artifact = existing.get();
            if (!Objects.equals(artifact.provider(), "MINIO")
                || !Objects.equals(artifact.bucket(), bucket)
                || !Objects.equals(artifact.objectKey(), objectKey)
                || !Objects.equals(artifact.objectKeyDigest(), objectKeyDigest)) {
                throw conflict(
                    "FIELD_UPLOAD_ARTIFACT_CONFLICT",
                    "同一上传对象角色对应的 MinIO 计划不一致"
                );
            }
            return artifact;
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO mobile_upload_object_artifacts (
                upload_id, object_role, provider, bucket, object_key,
                object_key_digest, state, attempt_count
            ) VALUES (
                :uploadId, :role, 'MINIO', :bucket, :objectKey,
                :objectKeyDigest, 'PLANNED', 0
            )
            """, new MapSqlParameterSource()
            .addValue("uploadId", uploadId)
            .addValue("role", role.name())
            .addValue("bucket", bucket)
            .addValue("objectKey", objectKey)
            .addValue("objectKeyDigest", objectKeyDigest), keyHolder, new String[]{"id"});
        Long artifactId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        return findArtifact(projectId, userId, uploadId, role)
            .filter(artifact -> Objects.equals(artifact.id(), artifactId))
            .orElseThrow(() -> conflict(
                "FIELD_UPLOAD_ARTIFACT_RESERVATION_LOST",
                "上传对象计划创建后无法读取"
            ));
    }

    public int transitionArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role,
        ArtifactState expectedState,
        ArtifactState nextState
    ) {
        if (role == null || expectedState == null || nextState == null
            || expectedState == nextState) {
            throw invalid(
                "FIELD_UPLOAD_ARTIFACT_TRANSITION_INVALID",
                "上传对象状态转换参数无效"
            );
        }
        int updated = jdbcTemplate.update("""
            UPDATE mobile_upload_object_artifacts artifact
            SET state = :nextState,
                updated_at = CURRENT_TIMESTAMP
            WHERE artifact.upload_id = :uploadId
              AND artifact.object_role = :role
              AND artifact.state = :expectedState
              AND EXISTS (
                  SELECT 1
                  FROM mobile_file_upload_requests request
                  WHERE request.id = artifact.upload_id
                    AND request.project_id = :projectId
                    AND request.user_id = :userId
              )
            """, scope(projectId, userId, uploadId)
            .addValue("role", role.name())
            .addValue("expectedState", expectedState.name())
            .addValue("nextState", nextState.name()));
        if (updated == 1) {
            return updated;
        }
        if (find(projectId, userId, uploadId).isEmpty()) {
            throw new BusinessException(
                "FIELD_UPLOAD_NOT_FOUND",
                "上传账本不存在或不属于当前项目员工",
                HttpStatus.NOT_FOUND
            );
        }
        if (findArtifact(projectId, userId, uploadId, role).isEmpty()) {
            throw new BusinessException(
                "FIELD_UPLOAD_ARTIFACT_NOT_FOUND",
                "上传对象计划不存在",
                HttpStatus.NOT_FOUND
            );
        }
        throw conflict(
            "FIELD_UPLOAD_ARTIFACT_STATE_CONFLICT",
            "上传对象账本状态已发生变化"
        );
    }

    @Transactional
    public Upload reserve(
        Long projectId,
        Long userId,
        String clientBatchId,
        BatchKind kind,
        int expectedSize,
        int batchIndex,
        String idempotencyKey,
        String originalName,
        String safeName,
        String detectedContentType,
        long sizeBytes,
        String note
    ) {
        validateBatch(kind, expectedSize, batchIndex);
        requireText(clientBatchId, "FIELD_UPLOAD_BATCH_ID_INVALID", "上传批次标识不能为空");
        requireText(idempotencyKey, "FIELD_UPLOAD_IDEMPOTENCY_KEY_INVALID", "上传幂等键不能为空");
        requireText(originalName, "FIELD_UPLOAD_NAME_INVALID", "上传文件名不能为空");
        requireText(safeName, "FIELD_UPLOAD_NAME_INVALID", "上传安全文件名不能为空");
        requireText(detectedContentType, "FIELD_UPLOAD_CONTENT_TYPE_INVALID", "上传文件类型不能为空");
        if (projectId == null || userId == null || sizeBytes < 0) {
            throw invalid("FIELD_UPLOAD_METADATA_INVALID", "上传账本元数据无效");
        }

        ensureBatchExists(projectId, userId, clientBatchId, kind, expectedSize);
        List<Batch> batches = lockBatch(projectId, userId, clientBatchId);
        if (batches.size() != 1) {
            throw conflict(
                "FIELD_UPLOAD_BATCH_CONFLICT",
                "上传批次不存在或账本记录不唯一"
            );
        }
        Batch batch = batches.getFirst();
        if (batch.kind() != kind || batch.expectedSize() != expectedSize) {
            throw conflict("FIELD_UPLOAD_BATCH_CONFLICT", "上传批次类型或文件数量已发生变化");
        }
        Optional<Upload> existing = lockIdempotentUpload(
            projectId,
            userId,
            idempotencyKey
        );
        if (existing.isPresent()) {
            Upload upload = existing.get();
            if (!matchesReservation(
                upload,
                batch,
                batchIndex,
                clientBatchId,
                kind,
                expectedSize,
                originalName,
                safeName,
                detectedContentType,
                sizeBytes,
                note
            )) {
                throw conflict(
                    "FIELD_UPLOAD_IDEMPOTENCY_CONFLICT",
                    "同一幂等键对应的上传内容或批次不一致"
                );
            }
            return upload;
        }
        if (batchIndexOccupied(batch.id(), batchIndex)) {
            throw conflict(
                "FIELD_UPLOAD_BATCH_INDEX_CONFLICT",
                "上传批次中的该位置已由另一请求占用"
            );
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO mobile_file_upload_requests (
                project_id, user_id, idempotency_key, batch_id, batch_index, state,
                original_name, safe_name, detected_content_type, size_bytes, note,
                attempt_count
            ) VALUES (
                :projectId, :userId, :idempotencyKey, :batchId, :batchIndex, 'UPLOADING',
                :originalName, :safeName, :detectedContentType, :sizeBytes, :note,
                1
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey)
            .addValue("batchId", batch.id())
            .addValue("batchIndex", batchIndex)
            .addValue("originalName", originalName)
            .addValue("safeName", safeName)
            .addValue("detectedContentType", detectedContentType)
            .addValue("sizeBytes", sizeBytes)
            .addValue("note", normalizeNullable(note)), keyHolder, new String[]{"id"});
        int reserved = jdbcTemplate.update("""
            UPDATE mobile_file_upload_batches
            SET reserved_count = reserved_count + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :batchId
              AND project_id = :projectId
              AND user_id = :userId
              AND reserved_count < expected_size
            """, new MapSqlParameterSource()
            .addValue("batchId", batch.id())
            .addValue("projectId", projectId)
            .addValue("userId", userId));
        if (reserved != 1) {
            throw conflict("FIELD_UPLOAD_BATCH_FULL", "上传批次已没有可预留位置");
        }
        Long uploadId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        return queryUpload(projectId, userId, uploadId).stream()
            .findFirst()
            .orElseThrow(() -> conflict(
                "FIELD_UPLOAD_RESERVATION_LOST",
                "上传账本创建后无法读取"
            ));
    }

    private boolean batchIndexOccupied(Long batchId, int batchIndex) {
        List<Long> ids = jdbcTemplate.query("""
            SELECT id
            FROM mobile_file_upload_requests
            WHERE batch_id = :batchId
              AND batch_index = :batchIndex
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("batchId", batchId)
            .addValue("batchIndex", batchIndex), (rs, rowNum) -> rs.getLong("id"));
        if (ids.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_BATCH_INDEX_CONFLICT",
                "上传批次位置存在多条账本记录"
            );
        }
        return !ids.isEmpty();
    }

    private Optional<Upload> lockIdempotentUpload(
        Long projectId,
        Long userId,
        String idempotencyKey
    ) {
        List<Long> ids = jdbcTemplate.query("""
            SELECT id
            FROM mobile_file_upload_requests
            WHERE project_id = :projectId
              AND user_id = :userId
              AND idempotency_key = :idempotencyKey
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey), (rs, rowNum) -> rs.getLong("id"));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        if (ids.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_IDEMPOTENCY_CONFLICT",
                "同一幂等键存在多条上传账本记录"
            );
        }
        return queryUpload(projectId, userId, ids.getFirst()).stream().findFirst();
    }

    private static boolean matchesReservation(
        Upload upload,
        Batch batch,
        int batchIndex,
        String clientBatchId,
        BatchKind kind,
        int expectedSize,
        String originalName,
        String safeName,
        String detectedContentType,
        long sizeBytes,
        String note
    ) {
        return Objects.equals(upload.batchId(), batch.id())
            && upload.batchIndex() == batchIndex
            && Objects.equals(upload.clientBatchId(), clientBatchId)
            && upload.kind() == kind
            && upload.expectedSize() == expectedSize
            && Objects.equals(upload.originalName(), originalName)
            && Objects.equals(upload.safeName(), safeName)
            && contentTypeMatches(upload, kind, detectedContentType)
            && upload.sizeBytes() == sizeBytes
            && Objects.equals(upload.note(), normalizeNullable(note));
    }

    private static boolean contentTypeMatches(
        Upload upload,
        BatchKind kind,
        String requestedContentType
    ) {
        if (Objects.equals(upload.detectedContentType(), requestedContentType)) {
            return true;
        }
        return kind == BatchKind.DOCUMENT
            && "application/octet-stream".equals(requestedContentType)
            && upload.detectedContentType() != null
            && !upload.detectedContentType().isBlank();
    }

    private List<Batch> lockBatch(Long projectId, Long userId, String clientBatchId) {
        return jdbcTemplate.query("""
            SELECT id, kind, expected_size, reserved_count
            FROM mobile_file_upload_batches
            WHERE project_id = :projectId
              AND user_id = :userId
              AND client_batch_id = :clientBatchId
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("clientBatchId", clientBatchId), (rs, rowNum) -> new Batch(
                rs.getLong("id"),
                BatchKind.valueOf(rs.getString("kind")),
                rs.getInt("expected_size"),
                rs.getInt("reserved_count")
            ));
    }

    private void lockScopedUpload(Long projectId, Long userId, Long uploadId) {
        List<Long> ids = jdbcTemplate.query("""
            SELECT id
            FROM mobile_file_upload_requests
            WHERE id = :uploadId
              AND project_id = :projectId
              AND user_id = :userId
            FOR UPDATE
            """, scope(projectId, userId, uploadId), (rs, rowNum) -> rs.getLong("id"));
        if (ids.size() != 1) {
            throw new BusinessException(
                "FIELD_UPLOAD_NOT_FOUND",
                "上传账本不存在或不属于当前项目员工",
                HttpStatus.NOT_FOUND
            );
        }
    }

    private void ensureBatchExists(
        Long projectId,
        Long userId,
        String clientBatchId,
        BatchKind kind,
        int expectedSize
    ) {
        jdbcTemplate.update("""
            INSERT INTO mobile_file_upload_batches (
                project_id, user_id, client_batch_id, kind, expected_size, reserved_count
            ) VALUES (
                :projectId, :userId, :clientBatchId, :kind, :expectedSize, 0
            )
            ON DUPLICATE KEY UPDATE
                id = id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("clientBatchId", clientBatchId)
            .addValue("kind", kind.name())
            .addValue("expectedSize", expectedSize));
    }

    private List<Upload> queryUpload(Long projectId, Long userId, Long uploadId) {
        return jdbcTemplate.query("""
            SELECT request.id, request.project_id, request.user_id,
                   request.idempotency_key, request.batch_id, request.batch_index,
                   batch.client_batch_id, batch.kind, batch.expected_size,
                   request.state, request.file_id, request.original_name,
                   request.safe_name, request.detected_content_type, request.size_bytes,
                   request.content_sha256, request.attempt_count, request.note,
                   request.error_code, request.error_message,
                   request.created_at, request.updated_at
            FROM mobile_file_upload_requests request
            JOIN mobile_file_upload_batches batch
              ON batch.id = request.batch_id
             AND batch.project_id = request.project_id
             AND batch.user_id = request.user_id
            WHERE request.id = :uploadId
              AND request.project_id = :projectId
              AND request.user_id = :userId
            """, new MapSqlParameterSource()
            .addValue("uploadId", uploadId)
            .addValue("projectId", projectId)
            .addValue("userId", userId), FieldUploadRepository::mapUpload);
    }

    private List<Artifact> queryArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role
    ) {
        if (role == null) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT artifact.id, artifact.upload_id, artifact.object_role,
                   artifact.provider, artifact.bucket, artifact.object_key,
                   artifact.object_key_digest, artifact.state,
                   artifact.attempt_count, artifact.created_at, artifact.updated_at
            FROM mobile_upload_object_artifacts artifact
            JOIN mobile_file_upload_requests request
              ON request.id = artifact.upload_id
             AND request.project_id = :projectId
             AND request.user_id = :userId
            WHERE artifact.upload_id = :uploadId
              AND artifact.object_role = :role
            """, scope(projectId, userId, uploadId).addValue("role", role.name()),
            FieldUploadRepository::mapArtifact);
    }

    private int requireStateUpdate(
        int updated,
        Long projectId,
        Long userId,
        Long uploadId
    ) {
        if (updated == 1) {
            return updated;
        }
        if (find(projectId, userId, uploadId).isEmpty()) {
            throw new BusinessException(
                "FIELD_UPLOAD_NOT_FOUND",
                "上传账本不存在或不属于当前项目员工",
                HttpStatus.NOT_FOUND
            );
        }
        throw conflict("FIELD_UPLOAD_STATE_CONFLICT", "上传账本状态已发生变化");
    }

    private static MapSqlParameterSource scope(
        Long projectId,
        Long userId,
        Long uploadId
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("uploadId", uploadId);
    }

    private static Upload mapUpload(ResultSet rs, int rowNum) throws SQLException {
        return new Upload(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getLong("user_id"),
            rs.getString("idempotency_key"),
            rs.getLong("batch_id"),
            rs.getInt("batch_index"),
            rs.getString("client_batch_id"),
            BatchKind.valueOf(rs.getString("kind")),
            rs.getInt("expected_size"),
            UploadState.valueOf(rs.getString("state")),
            rs.getObject("file_id", Long.class),
            rs.getString("original_name"),
            rs.getString("safe_name"),
            rs.getString("detected_content_type"),
            rs.getLong("size_bytes"),
            rs.getString("content_sha256"),
            rs.getInt("attempt_count"),
            rs.getString("note"),
            rs.getString("error_code"),
            rs.getString("error_message"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static Artifact mapArtifact(ResultSet rs, int rowNum) throws SQLException {
        return new Artifact(
            rs.getLong("id"),
            rs.getLong("upload_id"),
            ArtifactRole.valueOf(rs.getString("object_role")),
            rs.getString("provider"),
            rs.getString("bucket"),
            rs.getString("object_key"),
            rs.getString("object_key_digest"),
            ArtifactState.valueOf(rs.getString("state")),
            rs.getInt("attempt_count"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static void validateBatch(BatchKind kind, int expectedSize, int batchIndex) {
        if (kind == null
            || (kind == BatchKind.PHOTO && (expectedSize < 1 || expectedSize > 9))
            || (kind == BatchKind.PDF && expectedSize != 1)
            || (kind == BatchKind.DOCUMENT && (expectedSize < 1 || expectedSize > 9))
            || batchIndex < 0
            || batchIndex >= expectedSize) {
            throw invalid("FIELD_UPLOAD_BATCH_INVALID", "上传批次规则无效");
        }
    }

    private static void requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw invalid(code, message);
        }
    }

    private static String normalizeNullable(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static boolean isSha256(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static BusinessException invalid(String code, String message) {
        return new BusinessException(code, message, HttpStatus.PRECONDITION_FAILED);
    }

    private static BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    private record Batch(Long id, BatchKind kind, int expectedSize, int reservedCount) {
    }

    public enum BatchKind {
        PHOTO,
        PDF,
        DOCUMENT
    }

    public enum UploadState {
        UPLOADING,
        SCANNING,
        AVAILABLE,
        REJECTED
    }

    public enum ArtifactRole {
        QUARANTINE,
        PROMOTED
    }

    public enum ArtifactState {
        PLANNED,
        HELD,
        ATTACHED,
        CLEANUP_PENDING,
        CLEANING,
        CLEANED,
        DEAD
    }

    public record Upload(
        Long id,
        Long projectId,
        Long userId,
        String idempotencyKey,
        Long batchId,
        int batchIndex,
        String clientBatchId,
        BatchKind kind,
        int expectedSize,
        UploadState state,
        Long fileId,
        String originalName,
        String safeName,
        String detectedContentType,
        long sizeBytes,
        String contentSha256,
        int attemptCount,
        String note,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    public record Artifact(
        Long id,
        Long uploadId,
        ArtifactRole role,
        String provider,
        String bucket,
        String objectKey,
        String objectKeyDigest,
        ArtifactState state,
        int attemptCount,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
