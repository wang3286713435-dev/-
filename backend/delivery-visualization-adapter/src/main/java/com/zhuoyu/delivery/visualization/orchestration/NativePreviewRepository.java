package com.zhuoyu.delivery.visualization.orchestration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import com.zhuoyu.delivery.datasteward.storage.StorageService.ObjectWriteResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class NativePreviewRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public NativePreviewRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ActiveObjectVersion> findActiveObjectVersion(Long fileId) {
        return jdbcTemplate.query("""
            SELECT fov.id AS object_version_id,
                   fov.file_id,
                   fov.storage_object_id,
                   so.provider,
                   fov.storage_state,
                   COALESCE(fov.content_type, so.content_type) AS content_type,
                   COALESCE(fov.checksum, so.checksum) AS checksum,
                   COALESCE(fov.size_bytes, so.size_bytes) AS size_bytes,
                   COALESCE(fov.last_verified_at, so.last_verified_at) AS last_verified_at
            FROM data_file_object_versions fov
            JOIN data_storage_objects so ON so.id = fov.storage_object_id AND so.deleted = 0
            WHERE fov.file_id = :fileId
              AND fov.active = 1
              AND fov.deleted = 0
              AND fov.storage_state = 'OBJECT_STORED'
            ORDER BY fov.id DESC
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), NativePreviewRepository::mapActiveObject)
            .stream().findFirst();
    }

    public Optional<ConversionJobRecord> findJobByIdempotencyKey(String idempotencyKey) {
        return jdbcTemplate.query("""
            SELECT *
            FROM visualization_conversion_jobs
            WHERE idempotency_key = :idempotencyKey
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource("idempotencyKey", idempotencyKey), NativePreviewRepository::mapJob)
            .stream().findFirst();
    }

    public Optional<ConversionJobRecord> findCommittedJobAfterConflict(String idempotencyKey) {
        return jdbcTemplate.query("""
            SELECT *
            FROM visualization_conversion_jobs
            WHERE idempotency_key = :idempotencyKey
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("idempotencyKey", idempotencyKey), NativePreviewRepository::mapJob)
            .stream().findFirst();
    }

    public Optional<ConversionJobRecord> findJob(Long projectId, Long jobId) {
        return jdbcTemplate.query("""
            SELECT *
            FROM visualization_conversion_jobs
            WHERE id = :jobId
              AND project_id = :projectId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("projectId", projectId), NativePreviewRepository::mapJob)
            .stream().findFirst();
    }

    public Long insertJob(
        Long projectId,
        Long fileId,
        String assetUuid,
        Long sourceObjectVersionId,
        Long sourceRevisionId,
        String previewProfile,
        String provider,
        String idempotencyKey,
        Long userId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_conversion_jobs (
                project_id, file_id, asset_uuid, source_object_version_id, source_revision_id,
                preview_profile, selected_provider, status, progress_percent,
                idempotency_key, requested_by, started_at, created_by, updated_by
            ) VALUES (
                :projectId, :fileId, :assetUuid, :sourceObjectVersionId, :sourceRevisionId,
                :previewProfile, :provider, 'RUNNING', 10,
                :idempotencyKey, :userId, CURRENT_TIMESTAMP, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("assetUuid", assetUuid)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("sourceRevisionId", sourceRevisionId)
            .addValue("previewProfile", previewProfile)
            .addValue("provider", provider)
            .addValue("idempotencyKey", idempotencyKey)
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long insertQueuedJob(
        Long projectId,
        Long fileId,
        String assetUuid,
        Long sourceObjectVersionId,
        Long sourceRevisionId,
        String sourceExtension,
        String previewProfile,
        String provider,
        String idempotencyKey,
        int maxAttempts,
        Long userId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_conversion_jobs (
                project_id, file_id, asset_uuid, source_object_version_id, source_revision_id, source_extension,
                preview_profile, selected_provider, status, progress_percent,
                attempt_count, max_attempts, available_at, idempotency_key,
                requested_by, created_by, updated_by
            ) VALUES (
                :projectId, :fileId, :assetUuid, :sourceObjectVersionId, :sourceRevisionId, :sourceExtension,
                :previewProfile, :provider, 'QUEUED', 0,
                0, :maxAttempts, CURRENT_TIMESTAMP, :idempotencyKey,
                :userId, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("assetUuid", assetUuid)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("sourceRevisionId", sourceRevisionId)
            .addValue("sourceExtension", sourceExtension)
            .addValue("previewProfile", previewProfile)
            .addValue("provider", provider)
            .addValue("idempotencyKey", idempotencyKey)
            .addValue("maxAttempts", Math.max(maxAttempts, 1))
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public boolean restartFailedJob(Long jobId, Long userId) {
        int updated = jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET status = 'RUNNING',
                progress_percent = 10,
                last_error_code = NULL,
                last_error_message = NULL,
                requested_by = :userId,
                started_at = CURRENT_TIMESTAMP,
                completed_at = NULL,
                updated_by = :userId
            WHERE id = :jobId AND status = 'FAILED' AND deleted = 0
            """, new MapSqlParameterSource().addValue("jobId", jobId).addValue("userId", userId));
        return updated == 1;
    }

    public int nextAttemptNo(Long jobId) {
        Integer value = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(attempt_no), 0) + 1
            FROM visualization_conversion_attempts
            WHERE conversion_job_id = :jobId AND deleted = 0
            """, new MapSqlParameterSource("jobId", jobId), Integer.class);
        return value == null ? 1 : value;
    }

    public Long insertAttempt(Long jobId, String provider, int attemptNo, Long userId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_conversion_attempts (
                conversion_job_id, provider, attempt_no, status, started_at, created_by, updated_by
            ) VALUES (
                :jobId, :provider, :attemptNo, 'RUNNING', CURRENT_TIMESTAMP, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("provider", provider)
            .addValue("attemptNo", attemptNo)
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void completeAttempt(Long attemptId, Long userId) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_attempts
            SET status = 'READY', completed_at = CURRENT_TIMESTAMP, updated_by = :userId
            WHERE id = :attemptId AND deleted = 0
            """, new MapSqlParameterSource().addValue("attemptId", attemptId).addValue("userId", userId));
    }

    public void completeAttempt(
        Long attemptId,
        Long glbObjectId,
        Long thumbnailObjectId,
        long durationMs,
        Long userId
    ) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_attempts
            SET status = 'READY', completed_at = CURRENT_TIMESTAMP,
                duration_ms = :durationMs,
                output_glb_object_id = :glbObjectId,
                thumbnail_object_id = :thumbnailObjectId,
                updated_by = :userId
            WHERE id = :attemptId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("attemptId", attemptId)
            .addValue("durationMs", Math.max(durationMs, 0))
            .addValue("glbObjectId", glbObjectId)
            .addValue("thumbnailObjectId", thumbnailObjectId)
            .addValue("userId", userId));
    }

    public void failAttempt(Long attemptId, String code, String message, Long userId) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_attempts
            SET status = 'FAILED', completed_at = CURRENT_TIMESTAMP,
                failure_code = :code, failure_message = :message, updated_by = :userId
            WHERE id = :attemptId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("attemptId", attemptId)
            .addValue("code", code)
            .addValue("message", message)
            .addValue("userId", userId));
    }

    public void completeJob(Long jobId, Long userId) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET status = 'READY', progress_percent = 100, completed_at = CURRENT_TIMESTAMP,
                last_error_code = NULL, last_error_message = NULL,
                lease_owner = NULL, lease_until = NULL, last_heartbeat_at = NULL,
                updated_by = :userId
            WHERE id = :jobId AND deleted = 0
            """, new MapSqlParameterSource().addValue("jobId", jobId).addValue("userId", userId));
    }

    public void failJob(Long jobId, String code, String message, Long userId) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET status = 'FAILED', progress_percent = 100, completed_at = CURRENT_TIMESTAMP,
                last_error_code = :code, last_error_message = :message,
                lease_owner = NULL, lease_until = NULL, last_heartbeat_at = NULL,
                updated_by = :userId
            WHERE id = :jobId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("code", code)
            .addValue("message", message)
            .addValue("userId", userId));
    }

    public Optional<ConversionJobRecord> claimNextBlenderJob(String workerId, int leaseSeconds) {
        List<ConversionJobRecord> candidates = jdbcTemplate.query("""
            SELECT * FROM visualization_conversion_jobs
            WHERE selected_provider = 'BLENDER'
              AND deleted = 0
              AND attempt_count < max_attempts
              AND available_at <= CURRENT_TIMESTAMP
              AND (
                status = 'QUEUED'
                OR (status = 'RUNNING' AND lease_until < CURRENT_TIMESTAMP)
              )
            ORDER BY available_at, id
            LIMIT 1
            """, new MapSqlParameterSource(), NativePreviewRepository::mapJob);
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        ConversionJobRecord candidate = candidates.getFirst();
        int claimed = jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET status = 'RUNNING',
                progress_percent = 10,
                attempt_count = attempt_count + 1,
                lease_owner = :workerId,
                lease_until = DATE_ADD(CURRENT_TIMESTAMP, INTERVAL :leaseSeconds SECOND),
                last_heartbeat_at = CURRENT_TIMESTAMP,
                started_at = COALESCE(started_at, CURRENT_TIMESTAMP),
                last_error_code = NULL,
                last_error_message = NULL,
                updated_by = COALESCE(updated_by, requested_by)
            WHERE id = :jobId
              AND selected_provider = 'BLENDER'
              AND deleted = 0
              AND attempt_count < max_attempts
              AND (
                status = 'QUEUED'
                OR (status = 'RUNNING' AND lease_until < CURRENT_TIMESTAMP)
              )
            """, new MapSqlParameterSource()
            .addValue("jobId", candidate.id())
            .addValue("workerId", workerId)
            .addValue("leaseSeconds", Math.max(leaseSeconds, 30)));
        if (claimed != 1) {
            return Optional.empty();
        }
        return findJob(candidate.projectId(), candidate.id());
    }

    public void heartbeat(Long jobId, String workerId, int leaseSeconds) {
        jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET lease_until = DATE_ADD(CURRENT_TIMESTAMP, INTERVAL :leaseSeconds SECOND),
                last_heartbeat_at = CURRENT_TIMESTAMP
            WHERE id = :jobId AND status = 'RUNNING' AND lease_owner = :workerId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("workerId", workerId)
            .addValue("leaseSeconds", Math.max(leaseSeconds, 30)));
    }

    public int failRunningAttemptsAfterLeaseRecovery(
        Long jobId,
        String workerId,
        Long userId
    ) {
        return jdbcTemplate.update("""
            UPDATE visualization_conversion_attempts attempt
            JOIN visualization_conversion_jobs job ON job.id = attempt.conversion_job_id
            SET attempt.status = 'FAILED',
                attempt.completed_at = CURRENT_TIMESTAMP,
                attempt.failure_code = 'BLENDER_WORKER_LEASE_EXPIRED',
                attempt.failure_message = '前一 worker 租约已过期，本次任务由新 worker 恢复。',
                attempt.updated_by = :userId
            WHERE attempt.conversion_job_id = :jobId
              AND attempt.status = 'RUNNING'
              AND attempt.deleted = 0
              AND job.status = 'RUNNING'
              AND job.lease_owner = :workerId
              AND job.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("workerId", workerId)
            .addValue("userId", userId));
    }

    public boolean retryFailedJob(Long projectId, Long jobId, Long userId) {
        return jdbcTemplate.update("""
            UPDATE visualization_conversion_jobs
            SET status = 'QUEUED', progress_percent = 0,
                available_at = CURRENT_TIMESTAMP,
                lease_owner = NULL, lease_until = NULL, last_heartbeat_at = NULL,
                last_error_code = NULL, last_error_message = NULL,
                completed_at = NULL, requested_by = :userId, updated_by = :userId
            WHERE id = :jobId AND project_id = :projectId
              AND selected_provider = 'BLENDER'
              AND status = 'FAILED'
              AND attempt_count < max_attempts
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("projectId", projectId)
            .addValue("userId", userId)) == 1;
    }

    public Long insertStorageObject(ObjectWriteResult result, Long userId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, storage_state, migration_status,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :provider, :bucket, :objectKey, :etag, :checksum, :contentType, :sizeBytes,
                'DERIVATIVE', :sourceUriDigest, 'OBJECT_STORED', 'NOT_REQUIRED',
                :verifiedAt, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("provider", result.provider())
            .addValue("bucket", result.bucket())
            .addValue("objectKey", result.objectKey())
            .addValue("etag", result.etag())
            .addValue("checksum", result.checksum())
            .addValue("contentType", result.contentType())
            .addValue("sizeBytes", result.sizeBytes())
            .addValue("sourceUriDigest", result.sourceUriDigest())
            .addValue("verifiedAt", timestamp(result.verifiedAt()))
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void discardGeneratedStorageObjects(List<Long> objectIds, Long userId) {
        if (objectIds == null || objectIds.isEmpty()) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET deleted = 1, delete_token = id, updated_by = :userId
            WHERE id IN (:objectIds) AND source_provider = 'DERIVATIVE' AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("objectIds", objectIds)
            .addValue("userId", userId));
    }

    public Long upsertGeneratedDerivative(
        Long jobId,
        Long attemptId,
        Long sourceObjectVersionId,
        Long fileId,
        Long storageObjectId,
        String derivativeType,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt,
        Long userId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_file_derivatives (
                file_id, conversion_job_id, conversion_attempt_id, source_object_version_id,
                storage_object_id, derivative_type, provider, content_type, checksum, size_bytes,
                storage_state, generation_status, last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :jobId, :attemptId, :sourceObjectVersionId,
                :storageObjectId, :derivativeType, 'BLENDER', :contentType, :checksum, :sizeBytes,
                'OBJECT_STORED', 'READY', :verifiedAt, :userId, :userId
            )
            ON DUPLICATE KEY UPDATE
                conversion_job_id = VALUES(conversion_job_id),
                conversion_attempt_id = VALUES(conversion_attempt_id),
                source_object_version_id = VALUES(source_object_version_id),
                storage_object_id = VALUES(storage_object_id),
                provider = 'BLENDER', content_type = VALUES(content_type),
                checksum = VALUES(checksum), size_bytes = VALUES(size_bytes),
                storage_state = 'OBJECT_STORED', generation_status = 'READY',
                last_verified_at = VALUES(last_verified_at), updated_by = VALUES(updated_by),
                deleted = 0, delete_token = 0
            """, generatedArtifactParameters(jobId, attemptId, sourceObjectVersionId, fileId,
            storageObjectId, contentType, checksum, sizeBytes, verifiedAt, userId)
            .addValue("derivativeType", derivativeType));
        return jdbcTemplate.queryForObject("""
            SELECT id FROM data_file_derivatives
            WHERE file_id = :fileId AND derivative_type = :derivativeType AND deleted = 0
            ORDER BY id DESC LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("derivativeType", derivativeType), Long.class);
    }

    public Long upsertGeneratedArtifact(
        Long jobId,
        Long attemptId,
        Long sourceObjectVersionId,
        Long fileId,
        Long derivativeId,
        Long storageObjectId,
        String artifactType,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt,
        Long userId
    ) {
        Optional<Long> existing = jdbcTemplate.query("""
            SELECT id FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND artifact_type = :artifactType AND deleted = 0
            ORDER BY id DESC LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("artifactType", artifactType), (rs, rowNum) -> rs.getLong("id"))
            .stream().findFirst();
        MapSqlParameterSource parameters = generatedArtifactParameters(jobId, attemptId,
            sourceObjectVersionId, fileId, storageObjectId, contentType, checksum, sizeBytes, verifiedAt, userId)
            .addValue("derivativeId", derivativeId)
            .addValue("artifactType", artifactType);
        if (existing.isPresent()) {
            jdbcTemplate.update("""
                UPDATE data_preview_artifacts
                SET conversion_job_id = :jobId, conversion_attempt_id = :attemptId,
                    source_object_version_id = :sourceObjectVersionId,
                    derivative_id = :derivativeId, storage_object_id = :storageObjectId,
                    provider = 'BLENDER', content_type = :contentType,
                    checksum = :checksum, size_bytes = :sizeBytes,
                    preview_status = 'AVAILABLE', storage_state = 'OBJECT_STORED',
                    last_verified_at = :verifiedAt, updated_by = :userId
                WHERE id = :artifactId
                """, parameters.addValue("artifactId", existing.get()));
            return existing.get();
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_preview_artifacts (
                file_id, conversion_job_id, conversion_attempt_id, source_object_version_id,
                derivative_id, storage_object_id, artifact_type, provider,
                content_type, checksum, size_bytes, preview_status, storage_state,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :jobId, :attemptId, :sourceObjectVersionId,
                :derivativeId, :storageObjectId, :artifactType, 'BLENDER',
                :contentType, :checksum, :sizeBytes, 'AVAILABLE', 'OBJECT_STORED',
                :verifiedAt, :userId, :userId
            )
            """, parameters, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private MapSqlParameterSource generatedArtifactParameters(
        Long jobId,
        Long attemptId,
        Long sourceObjectVersionId,
        Long fileId,
        Long storageObjectId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt,
        Long userId
    ) {
        return new MapSqlParameterSource()
            .addValue("jobId", jobId)
            .addValue("attemptId", attemptId)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("fileId", fileId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("contentType", contentType)
            .addValue("checksum", checksum)
            .addValue("sizeBytes", sizeBytes)
            .addValue("verifiedAt", timestamp(verifiedAt))
            .addValue("userId", userId);
    }

    public Long upsertNativeDerivative(
        Long jobId,
        Long sourceObjectVersionId,
        Long fileId,
        Long storageObjectId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt,
        Long userId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_file_derivatives (
                file_id, conversion_job_id, source_object_version_id, storage_object_id,
                derivative_type, provider, content_type, checksum, size_bytes,
                storage_state, generation_status, last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :jobId, :sourceObjectVersionId, :storageObjectId,
                'QUICK_3D_NATIVE', 'NATIVE_GLTF', :contentType, :checksum, :sizeBytes,
                'OBJECT_STORED', 'READY', :verifiedAt, :userId, :userId
            )
            ON DUPLICATE KEY UPDATE
                conversion_job_id = VALUES(conversion_job_id),
                source_object_version_id = VALUES(source_object_version_id),
                storage_object_id = VALUES(storage_object_id),
                provider = 'NATIVE_GLTF',
                content_type = VALUES(content_type),
                checksum = VALUES(checksum),
                size_bytes = VALUES(size_bytes),
                storage_state = 'OBJECT_STORED',
                generation_status = 'READY',
                last_verified_at = VALUES(last_verified_at),
                updated_by = VALUES(updated_by),
                deleted = 0,
                delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("jobId", jobId)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("contentType", contentType)
            .addValue("checksum", checksum)
            .addValue("sizeBytes", sizeBytes)
            .addValue("verifiedAt", timestamp(verifiedAt))
            .addValue("userId", userId));
        return jdbcTemplate.queryForObject("""
            SELECT id FROM data_file_derivatives
            WHERE file_id = :fileId AND derivative_type = 'QUICK_3D_NATIVE' AND deleted = 0
            ORDER BY id DESC LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), Long.class);
    }

    public Long upsertNativeArtifact(
        Long jobId,
        Long sourceObjectVersionId,
        Long fileId,
        Long derivativeId,
        Long storageObjectId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt,
        Long userId
    ) {
        Optional<Long> existing = jdbcTemplate.query("""
            SELECT id FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND artifact_type = 'QUICK_3D' AND deleted = 0
            ORDER BY id DESC LIMIT 1
            """, new MapSqlParameterSource("jobId", jobId), (rs, rowNum) -> rs.getLong("id"))
            .stream().findFirst();
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("jobId", jobId)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("derivativeId", derivativeId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("contentType", contentType)
            .addValue("checksum", checksum)
            .addValue("sizeBytes", sizeBytes)
            .addValue("verifiedAt", timestamp(verifiedAt))
            .addValue("userId", userId);
        if (existing.isPresent()) {
            jdbcTemplate.update("""
                UPDATE data_preview_artifacts
                SET conversion_job_id = :jobId,
                    source_object_version_id = :sourceObjectVersionId,
                    derivative_id = :derivativeId,
                    storage_object_id = :storageObjectId,
                    provider = 'NATIVE_GLTF',
                    content_type = :contentType,
                    checksum = :checksum,
                    size_bytes = :sizeBytes,
                    preview_status = 'AVAILABLE',
                    storage_state = 'OBJECT_STORED',
                    last_verified_at = :verifiedAt,
                    updated_by = :userId
                WHERE id = :artifactId
                """, parameters.addValue("artifactId", existing.get()));
            return existing.get();
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_preview_artifacts (
                file_id, conversion_job_id, source_object_version_id, derivative_id, storage_object_id,
                artifact_type, provider, content_type, checksum, size_bytes,
                preview_status, storage_state, last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :jobId, :sourceObjectVersionId, :derivativeId, :storageObjectId,
                'QUICK_3D', 'NATIVE_GLTF', :contentType, :checksum, :sizeBytes,
                'AVAILABLE', 'OBJECT_STORED', :verifiedAt, :userId, :userId
            )
            """, parameters, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Optional<ArtifactRecord> findArtifactForJob(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND artifact_type = 'QUICK_3D' AND deleted = 0
            ORDER BY id DESC LIMIT 1
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapArtifact)
            .stream().findFirst();
    }

    public List<ArtifactRecord> listArtifactsForJob(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND deleted = 0
            ORDER BY CASE artifact_type WHEN 'QUICK_3D' THEN 0 WHEN 'THUMBNAIL' THEN 1 ELSE 2 END, id
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapArtifact);
    }

    public List<ArtifactRecord> listCommittedArtifactsForJob(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND deleted = 0
            ORDER BY CASE artifact_type WHEN 'QUICK_3D' THEN 0 WHEN 'THUMBNAIL' THEN 1 ELSE 2 END, id
            FOR UPDATE
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapArtifact);
    }

    public Optional<ArtifactRecord> findCommittedArtifactForJob(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM data_preview_artifacts
            WHERE conversion_job_id = :jobId AND artifact_type = 'QUICK_3D' AND deleted = 0
            ORDER BY id DESC LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapArtifact)
            .stream().findFirst();
    }

    public Optional<ArtifactRecord> findArtifact(Long projectId, Long artifactId) {
        return jdbcTemplate.query("""
            SELECT pa.*
            FROM data_preview_artifacts pa
            JOIN data_file_resources f ON f.id = pa.file_id AND f.deleted = 0
            WHERE pa.id = :artifactId AND f.project_id = :projectId AND pa.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("artifactId", artifactId)
            .addValue("projectId", projectId), NativePreviewRepository::mapArtifact)
            .stream().findFirst();
    }

    public List<AttemptRecord> listAttempts(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_conversion_attempts
            WHERE conversion_job_id = :jobId AND deleted = 0
            ORDER BY attempt_no
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapAttempt);
    }

    public List<AttemptRecord> listCommittedAttempts(Long jobId) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_conversion_attempts
            WHERE conversion_job_id = :jobId AND deleted = 0
            ORDER BY attempt_no
            FOR UPDATE
            """, new MapSqlParameterSource("jobId", jobId), NativePreviewRepository::mapAttempt);
    }

    public Long insertTicket(
        String ticket,
        Long projectId,
        Long fileId,
        Long artifactId,
        Long jobId,
        Long userId,
        String traceId,
        Instant expiresAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_artifact_tickets (
                ticket, project_id, file_id, artifact_id, conversion_job_id,
                user_id, action, trace_id, status, expires_at
            ) VALUES (
                :ticket, :projectId, :fileId, :artifactId, :jobId,
                :userId, 'VIEW', :traceId, 'ACTIVE', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("ticket", ticket)
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("artifactId", artifactId)
            .addValue("jobId", jobId)
            .addValue("userId", userId)
            .addValue("traceId", traceId)
            .addValue("expiresAt", timestamp(expiresAt)), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Optional<ArtifactTicketRecord> findTicket(String ticket) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_artifact_tickets WHERE ticket = :ticket
            """, new MapSqlParameterSource("ticket", ticket), NativePreviewRepository::mapTicket)
            .stream().findFirst();
    }

    public void markTicketExpired(Long ticketId) {
        jdbcTemplate.update("""
            UPDATE visualization_artifact_tickets SET status = 'EXPIRED'
            WHERE id = :ticketId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("ticketId", ticketId));
    }

    public void markTicketUsed(Long ticketId) {
        jdbcTemplate.update("""
            UPDATE visualization_artifact_tickets SET used_at = CURRENT_TIMESTAMP
            WHERE id = :ticketId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("ticketId", ticketId));
    }

    private static ActiveObjectVersion mapActiveObject(ResultSet rs, int rowNum) throws SQLException {
        return new ActiveObjectVersion(
            rs.getLong("object_version_id"), rs.getLong("file_id"), rs.getLong("storage_object_id"),
            rs.getString("provider"), rs.getString("storage_state"), rs.getString("content_type"),
            rs.getString("checksum"), nullableLong(rs, "size_bytes"), instant(rs, "last_verified_at")
        );
    }

    private static ConversionJobRecord mapJob(ResultSet rs, int rowNum) throws SQLException {
        return new ConversionJobRecord(
            rs.getLong("id"), rs.getLong("project_id"), rs.getLong("file_id"), rs.getString("asset_uuid"),
            nullableLong(rs, "source_object_version_id"), nullableLong(rs, "source_revision_id"),
            rs.getString("source_extension"), rs.getString("preview_profile"),
            rs.getString("selected_provider"), rs.getString("status"), rs.getInt("progress_percent"),
            rs.getInt("attempt_count"), rs.getInt("max_attempts"), rs.getString("idempotency_key"),
            rs.getString("last_error_code"), rs.getString("last_error_message"),
            nullableLong(rs, "requested_by"), instant(rs, "available_at"), rs.getString("lease_owner"),
            instant(rs, "lease_until"), instant(rs, "created_at"), instant(rs, "updated_at")
        );
    }

    private static AttemptRecord mapAttempt(ResultSet rs, int rowNum) throws SQLException {
        return new AttemptRecord(
            rs.getLong("id"), rs.getLong("conversion_job_id"), rs.getString("provider"),
            rs.getInt("attempt_no"), rs.getString("status"), instant(rs, "started_at"),
            instant(rs, "completed_at"), nullableLong(rs, "duration_ms"),
            nullableLong(rs, "output_glb_object_id"), nullableLong(rs, "thumbnail_object_id"),
            rs.getString("failure_code"), rs.getString("failure_message")
        );
    }

    private static ArtifactRecord mapArtifact(ResultSet rs, int rowNum) throws SQLException {
        return new ArtifactRecord(
            rs.getLong("id"), rs.getLong("file_id"), nullableLong(rs, "conversion_job_id"),
            nullableLong(rs, "conversion_attempt_id"), nullableLong(rs, "source_object_version_id"),
            nullableLong(rs, "derivative_id"),
            nullableLong(rs, "storage_object_id"), rs.getString("artifact_type"), rs.getString("provider"),
            rs.getString("content_type"), rs.getString("checksum"), nullableLong(rs, "size_bytes"),
            rs.getString("preview_status"), rs.getString("storage_state"), instant(rs, "last_verified_at")
        );
    }

    private static ArtifactTicketRecord mapTicket(ResultSet rs, int rowNum) throws SQLException {
        return new ArtifactTicketRecord(
            rs.getLong("id"), rs.getString("ticket"), rs.getLong("project_id"), rs.getLong("file_id"),
            rs.getLong("artifact_id"), rs.getLong("conversion_job_id"), rs.getLong("user_id"),
            rs.getString("action"), rs.getString("trace_id"), rs.getString("status"),
            instant(rs, "expires_at"), instant(rs, "used_at")
        );
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    public record ActiveObjectVersion(
        Long id,
        Long fileId,
        Long storageObjectId,
        String provider,
        String storageState,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }

    public record ConversionJobRecord(
        Long id,
        Long projectId,
        Long fileId,
        String assetUuid,
        Long sourceObjectVersionId,
        Long sourceRevisionId,
        String sourceExtension,
        String previewProfile,
        String selectedProvider,
        String status,
        Integer progressPercent,
        Integer attemptCount,
        Integer maxAttempts,
        String idempotencyKey,
        String lastErrorCode,
        String lastErrorMessage,
        Long requestedBy,
        Instant availableAt,
        String leaseOwner,
        Instant leaseUntil,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    public record AttemptRecord(
        Long id,
        Long jobId,
        String provider,
        Integer attemptNo,
        String status,
        Instant startedAt,
        Instant completedAt,
        Long durationMs,
        Long outputGlbObjectId,
        Long thumbnailObjectId,
        String failureCode,
        String failureMessage
    ) {
    }

    public record ArtifactRecord(
        Long id,
        Long fileId,
        Long conversionJobId,
        Long conversionAttemptId,
        Long sourceObjectVersionId,
        Long derivativeId,
        Long storageObjectId,
        String artifactType,
        String provider,
        String contentType,
        String checksum,
        Long sizeBytes,
        String previewStatus,
        String storageState,
        Instant lastVerifiedAt
    ) {
    }

    public record ArtifactTicketRecord(
        Long id,
        String ticket,
        Long projectId,
        Long fileId,
        Long artifactId,
        Long conversionJobId,
        Long userId,
        String action,
        String traceId,
        String status,
        Instant expiresAt,
        Instant usedAt
    ) {
    }
}
