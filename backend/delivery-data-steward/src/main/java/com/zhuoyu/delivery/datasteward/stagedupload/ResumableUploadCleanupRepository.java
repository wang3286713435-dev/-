package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ResumableUploadCleanupRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ResumableUploadCleanupRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public List<CleanupClaim> claimDue(String leaseOwner, int limit, Instant now, Instant leaseUntil) {
        List<CleanupCandidate> candidates = jdbcTemplate.query("""
            SELECT task.id AS task_id, task.session_id, task.entry_id, task.storage_object_id,
                   object.provider, object.bucket, object.object_key, object.etag, object.checksum,
                   object.content_type, object.size_bytes, object.source_uri_digest, object.last_verified_at,
                   (SELECT COUNT(1) FROM data_file_object_versions version
                    WHERE version.storage_object_id = object.id AND version.deleted = 0) AS version_reference_count
            FROM data_file_upload_cleanup_tasks task
            JOIN data_storage_objects object ON object.id = task.storage_object_id
            WHERE task.status IN ('PENDING', 'RETRYING')
              AND (task.next_attempt_at IS NULL OR task.next_attempt_at <= :now)
              AND (task.lease_until IS NULL OR task.lease_until < :now)
              AND object.source_provider = 'RESUMABLE_UPLOAD'
              AND object.deleted = 0
            ORDER BY task.id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", limit), (rs, rowNum) -> new CleanupCandidate(
                rs.getLong("task_id"), rs.getString("session_id"), rs.getObject("entry_id", Long.class),
                rs.getLong("storage_object_id"), rs.getLong("version_reference_count"),
                new StorageService.ObjectWriteResult(
                    rs.getString("provider"), rs.getString("bucket"), rs.getString("object_key"),
                    rs.getString("etag"), rs.getString("checksum"), rs.getString("content_type"),
                    rs.getLong("size_bytes"), rs.getString("source_uri_digest"),
                    rs.getTimestamp("last_verified_at").toInstant()
                )
            ));
        List<CleanupClaim> claims = new ArrayList<>();
        for (CleanupCandidate candidate : candidates) {
            if (candidate.versionReferenceCount() > 0) {
                markReferenced(candidate.taskId(), now);
                continue;
            }
            int claimed = jdbcTemplate.update("""
                UPDATE data_file_upload_cleanup_tasks
                SET status = 'CLAIMED', lease_owner = :leaseOwner, lease_until = :leaseUntil,
                    attempt_count = attempt_count + 1, last_error_code = NULL
                WHERE id = :taskId
                  AND status IN ('PENDING', 'RETRYING')
                  AND (lease_until IS NULL OR lease_until < :now)
                """, new MapSqlParameterSource()
                .addValue("leaseOwner", leaseOwner)
                .addValue("leaseUntil", Timestamp.from(leaseUntil))
                .addValue("taskId", candidate.taskId())
                .addValue("now", Timestamp.from(now)));
            if (claimed == 1) {
                claims.add(new CleanupClaim(
                    candidate.taskId(), candidate.sessionId(), candidate.entryId(), candidate.storageObjectId(),
                    candidate.object(), leaseOwner
                ));
            }
        }
        return List.copyOf(claims);
    }

    @Transactional
    public void complete(CleanupClaim claim, Instant now) {
        int references = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_object_versions
            WHERE storage_object_id = :storageObjectId
              AND deleted = 0
            """, new MapSqlParameterSource("storageObjectId", claim.storageObjectId()), Integer.class);
        if (references > 0) {
            markReferenced(claim.taskId(), now);
            return;
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_cleanup_tasks
            SET status = 'CLEANED', lease_owner = NULL, lease_until = NULL,
                completed_at = :completedAt, last_error_code = NULL
            WHERE id = :taskId
              AND status = 'CLAIMED'
              AND lease_owner = :leaseOwner
            """, new MapSqlParameterSource()
            .addValue("taskId", claim.taskId())
            .addValue("leaseOwner", claim.leaseOwner())
            .addValue("completedAt", Timestamp.from(now)));
        if (updated != 1) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET deleted = 1, delete_token = id, storage_state = 'DELETED', migration_status = 'CLEANED',
                updated_at = :updatedAt
            WHERE id = :storageObjectId
              AND source_provider = 'RESUMABLE_UPLOAD'
              AND deleted = 0
              AND NOT EXISTS (
                  SELECT 1 FROM data_file_object_versions version
                  WHERE version.storage_object_id = data_storage_objects.id
                    AND version.deleted = 0
              )
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", claim.storageObjectId())
            .addValue("updatedAt", Timestamp.from(now)));
    }

    @Transactional
    public void retry(CleanupClaim claim, Instant retryAt, String errorCode) {
        jdbcTemplate.update("""
            UPDATE data_file_upload_cleanup_tasks
            SET status = 'RETRYING', lease_owner = NULL, lease_until = NULL,
                next_attempt_at = :retryAt, last_error_code = :errorCode
            WHERE id = :taskId
              AND status = 'CLAIMED'
              AND lease_owner = :leaseOwner
            """, new MapSqlParameterSource()
            .addValue("taskId", claim.taskId())
            .addValue("leaseOwner", claim.leaseOwner())
            .addValue("retryAt", Timestamp.from(retryAt))
            .addValue("errorCode", errorCode));
    }

    private void markReferenced(Long taskId, Instant now) {
        jdbcTemplate.update("""
            UPDATE data_file_upload_cleanup_tasks
            SET status = 'CLEANED', lease_owner = NULL, lease_until = NULL,
                completed_at = :completedAt, last_error_code = 'UPLOAD_OBJECT_REFERENCED'
            WHERE id = :taskId
              AND status IN ('PENDING', 'RETRYING', 'CLAIMED')
            """, new MapSqlParameterSource()
            .addValue("taskId", taskId)
            .addValue("completedAt", Timestamp.from(now)));
    }

    public record CleanupClaim(
        Long taskId,
        String sessionId,
        Long entryId,
        Long storageObjectId,
        StorageService.ObjectWriteResult object,
        String leaseOwner
    ) {
    }

    private record CleanupCandidate(
        Long taskId,
        String sessionId,
        Long entryId,
        Long storageObjectId,
        Long versionReferenceCount,
        StorageService.ObjectWriteResult object
    ) {
    }
}
