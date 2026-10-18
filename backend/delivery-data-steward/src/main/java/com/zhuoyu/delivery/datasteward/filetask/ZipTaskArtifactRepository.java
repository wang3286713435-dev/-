package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.CleanupCandidate;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.ArtifactInput;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ZipTaskArtifactRepository implements ZipTaskArtifactStore {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ZipTaskArtifactRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    public void registerReadyArtifact(FileTaskStore.TaskLease lease, ArtifactInput artifact) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(artifact, "artifact");
        if (lease.taskType() != FileTaskStore.TaskType.ZIP) {
            throw new IllegalArgumentException("only ZIP tasks can register download artifacts");
        }
        int inserted = jdbcTemplate.update("""
            INSERT INTO data_collaboration_file_task_artifacts (
                artifact_uuid, project_id, task_id, artifact_type,
                storage_object_id, object_version_id, checksum, size_bytes,
                state, expires_at, created_at, updated_at
            )
            SELECT :artifactUuid, task.project_id, task.id, 'ZIP',
                   :storageObjectId, :objectVersionId, :checksum, :sizeBytes,
                   'READY', :expiresAt, :createdAt, :createdAt
              FROM data_collaboration_file_tasks task
             WHERE task.id = :taskId
               AND task.project_id = :projectId
               AND task.task_type = 'ZIP'
               AND task.state = 'RUNNING'
               AND task.lease_owner = :leaseOwner
               AND task.lease_epoch = :leaseEpoch
               AND task.lease_token = :leaseToken
               AND task.lease_expires_at > :createdAt
               AND task.expires_at = :expiresAt
            """, leaseParameters(lease)
            .addValue("artifactUuid", artifact.artifactUuid().toString())
            .addValue("storageObjectId", artifact.storageObjectId())
            .addValue("objectVersionId", artifact.objectVersionId())
            .addValue("checksum", artifact.checksum())
            .addValue("sizeBytes", artifact.sizeBytes())
            .addValue("expiresAt", Timestamp.from(artifact.expiresAt()))
            .addValue("createdAt", Timestamp.from(artifact.createdAt())));
        if (inserted != 1) {
            throw staleLease();
        }
    }

    @Override
    public Optional<DownloadGrant> findReadyArtifact(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        Instant now
    ) {
        requireArtifactScope(projectId, taskUuid, artifactUuid, now);
        List<DownloadGrant> artifacts = jdbcTemplate.query("""
            SELECT task.project_id, task.task_uuid, artifact.artifact_uuid,
                   artifact.storage_object_id, artifact.object_version_id,
                   artifact.checksum, artifact.size_bytes
              FROM data_collaboration_file_tasks task
              JOIN data_collaboration_file_task_artifacts artifact
                ON artifact.project_id = task.project_id
               AND artifact.task_id = task.id
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND task.task_type = 'ZIP'
               AND task.state = 'SUCCEEDED'
               AND task.expires_at > :now
               AND artifact.artifact_uuid = :artifactUuid
               AND artifact.state = 'READY'
               AND artifact.expires_at > :now
             LIMIT 2
            """, artifactScopeParameters(projectId, taskUuid, artifactUuid, now),
            (row, rowNumber) -> new DownloadGrant(
                row.getLong("project_id"),
                UUID.fromString(row.getString("task_uuid")),
                UUID.fromString(row.getString("artifact_uuid")),
                row.getLong("storage_object_id"),
                row.getObject("object_version_id", Long.class),
                row.getString("checksum"),
                row.getLong("size_bytes")
            ));
        return artifacts.size() == 1 ? Optional.of(artifacts.getFirst()) : Optional.empty();
    }

    @Override
    public Optional<DownloadGrant> findReadyArtifact(
        long projectId,
        UUID taskUuid,
        Instant now
    ) {
        requireTaskScope(projectId, taskUuid, now);
        List<DownloadGrant> artifacts = jdbcTemplate.query("""
            SELECT task.project_id, task.task_uuid, artifact.artifact_uuid,
                   artifact.storage_object_id, artifact.object_version_id,
                   artifact.checksum, artifact.size_bytes
              FROM data_collaboration_file_tasks task
              JOIN data_collaboration_file_task_artifacts artifact
                ON artifact.project_id = task.project_id
               AND artifact.task_id = task.id
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND task.task_type = 'ZIP'
               AND task.state = 'SUCCEEDED'
               AND task.expires_at > :now
               AND artifact.state = 'READY'
               AND artifact.expires_at > :now
             LIMIT 2
            """, taskScopeParameters(projectId, taskUuid, now),
            (row, rowNumber) -> new DownloadGrant(
                row.getLong("project_id"),
                UUID.fromString(row.getString("task_uuid")),
                UUID.fromString(row.getString("artifact_uuid")),
                row.getLong("storage_object_id"),
                row.getObject("object_version_id", Long.class),
                row.getString("checksum"),
                row.getLong("size_bytes")
            ));
        return artifacts.size() == 1 ? Optional.of(artifacts.getFirst()) : Optional.empty();
    }

    @Override
    public void issueDownloadTicket(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        String ticketDigest,
        long issuedTo,
        Instant issuedAt,
        Instant expiresAt
    ) {
        if (projectId <= 0L || issuedTo <= 0L) {
            throw new IllegalArgumentException("projectId and issuedTo must be positive");
        }
        Objects.requireNonNull(taskUuid, "taskUuid");
        Objects.requireNonNull(artifactUuid, "artifactUuid");
        requireTicketDigest(ticketDigest);
        Objects.requireNonNull(issuedAt, "issuedAt");
        if (expiresAt == null || !expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("ticket expiry must be after issuance");
        }
        int inserted = jdbcTemplate.update("""
            INSERT INTO data_collaboration_file_task_download_tickets (
                ticket_digest, project_id, task_id, artifact_id,
                issued_to, state, issued_at, expires_at,
                created_at, updated_at
            )
            SELECT :ticketDigest, task.project_id, task.id, artifact.id,
                   :issuedTo, 'ACTIVE', :issuedAt, :expiresAt,
                   :issuedAt, :issuedAt
              FROM data_collaboration_file_tasks task
              JOIN data_collaboration_file_task_artifacts artifact
                ON artifact.project_id = task.project_id
               AND artifact.task_id = task.id
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND task.task_type = 'ZIP'
               AND task.state = 'SUCCEEDED'
               AND task.expires_at >= :expiresAt
               AND artifact.artifact_uuid = :artifactUuid
               AND artifact.state = 'READY'
               AND :expiresAt <= artifact.expires_at
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskUuid", taskUuid.toString())
            .addValue("artifactUuid", artifactUuid.toString())
            .addValue("ticketDigest", ticketDigest)
            .addValue("issuedTo", issuedTo)
            .addValue("issuedAt", Timestamp.from(issuedAt))
            .addValue("expiresAt", Timestamp.from(expiresAt)));
        if (inserted != 1) {
            throw artifactNotReady();
        }
    }

    @Override
    @Transactional
    public Optional<DownloadGrant> consumeDownloadTicket(
        String ticketDigest,
        long issuedTo,
        Instant now
    ) {
        requireTicketDigest(ticketDigest);
        if (issuedTo <= 0L) {
            throw new IllegalArgumentException("issuedTo must be positive");
        }
        Objects.requireNonNull(now, "now");
        List<TicketClaim> claims = jdbcTemplate.query("""
            SELECT ticket.id AS ticket_id, ticket.row_version AS ticket_row_version,
                   task.project_id, task.task_uuid, artifact.artifact_uuid,
                   artifact.storage_object_id, artifact.object_version_id,
                   artifact.checksum, artifact.size_bytes
              FROM data_collaboration_file_task_download_tickets ticket
              JOIN data_collaboration_file_tasks task
                ON task.project_id = ticket.project_id
               AND task.id = ticket.task_id
              JOIN data_collaboration_file_task_artifacts artifact
                ON artifact.project_id = ticket.project_id
               AND artifact.id = ticket.artifact_id
               AND artifact.task_id = ticket.task_id
             WHERE ticket.ticket_digest = :ticketDigest
               AND ticket.issued_to = :issuedTo
               AND ticket.state = 'ACTIVE'
               AND ticket.expires_at > :now
               AND task.task_type = 'ZIP'
               AND task.state = 'SUCCEEDED'
               AND task.expires_at > :now
               AND artifact.state = 'READY'
               AND artifact.expires_at > :now
             LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("ticketDigest", ticketDigest)
            .addValue("issuedTo", issuedTo)
            .addValue("now", Timestamp.from(now)),
            (row, rowNumber) -> new TicketClaim(
                row.getLong("ticket_id"),
                row.getLong("ticket_row_version"),
                new DownloadGrant(
                    row.getLong("project_id"),
                    UUID.fromString(row.getString("task_uuid")),
                    UUID.fromString(row.getString("artifact_uuid")),
                    row.getLong("storage_object_id"),
                    row.getObject("object_version_id", Long.class),
                    row.getString("checksum"),
                    row.getLong("size_bytes")
                )
            ));
        if (claims.size() != 1) {
            return Optional.empty();
        }
        return Optional.of(claims.getFirst().grant());
    }

    @Override
    public int revokeDownloadTickets(long projectId, UUID taskUuid, Instant now) {
        requireTaskScope(projectId, taskUuid, now);
        return jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_download_tickets ticket
            JOIN data_collaboration_file_tasks task
              ON task.project_id = ticket.project_id
             AND task.id = ticket.task_id
               SET ticket.state = 'REVOKED',
                   ticket.revoked_at = :now,
                   ticket.row_version = ticket.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND ticket.state = 'ACTIVE'
            """, taskScopeParameters(projectId, taskUuid, now));
    }

    @Override
    @Transactional
    public int expireDownloadTickets(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<Long> ticketIds = jdbcTemplate.query("""
            SELECT id
              FROM data_collaboration_file_task_download_tickets
             WHERE state = 'ACTIVE'
               AND expires_at <= :now
             ORDER BY expires_at, id
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            (row, rowNumber) -> row.getLong("id"));
        if (ticketIds.isEmpty()) {
            return 0;
        }
        return jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_download_tickets
               SET state = 'EXPIRED',
                   row_version = row_version + 1
             WHERE id IN (:ticketIds)
               AND state = 'ACTIVE'
               AND expires_at <= :now
            """, new MapSqlParameterSource()
            .addValue("ticketIds", ticketIds)
            .addValue("now", Timestamp.from(now)));
    }

    @Override
    public List<CleanupCandidate> listExpiredCleanupCandidates(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbcTemplate.query("""
            SELECT task.project_id, task.task_uuid, artifact.artifact_uuid, artifact.state,
                   artifact.storage_object_id, artifact.object_version_id,
                   artifact.checksum, artifact.size_bytes, artifact.row_version,
                   artifact.expires_at
              FROM data_collaboration_file_task_artifacts artifact
              JOIN data_collaboration_file_tasks task
                ON task.project_id = artifact.project_id
               AND task.id = artifact.task_id
             WHERE task.task_type = 'ZIP'
               AND artifact.state IN ('READY', 'CLEANUP_PENDING')
               AND (
                   (task.state = 'EXPIRED' AND artifact.expires_at <= :now)
                   OR (
                       task.state = 'CANCELLED'
                       AND artifact.state = 'CLEANUP_PENDING'
                   )
               )
             ORDER BY artifact.expires_at, artifact.id
             LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            (row, rowNumber) -> new CleanupCandidate(
                row.getLong("project_id"),
                UUID.fromString(row.getString("task_uuid")),
                UUID.fromString(row.getString("artifact_uuid")),
                row.getString("state"),
                row.getLong("storage_object_id"),
                row.getObject("object_version_id", Long.class),
                row.getString("checksum"),
                row.getLong("size_bytes"),
                row.getLong("row_version"),
                row.getTimestamp("expires_at").toInstant()
            ));
    }

    @Override
    public void markCleanupPending(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long expectedRowVersion,
        Instant now
    ) {
        requireArtifactScope(projectId, taskUuid, artifactUuid, now);
        if (expectedRowVersion < 0L) {
            throw new IllegalArgumentException("expectedRowVersion must not be negative");
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_artifacts artifact
            JOIN data_collaboration_file_tasks task
              ON task.project_id = artifact.project_id
             AND task.id = artifact.task_id
               SET artifact.state = 'CLEANUP_PENDING',
                   artifact.cleanup_started_at = :now,
                   artifact.row_version = artifact.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND task.task_type = 'ZIP'
               AND task.state = 'EXPIRED'
               AND artifact.artifact_uuid = :artifactUuid
               AND artifact.state = 'READY'
               AND artifact.row_version = :rowVersion
               AND artifact.expires_at <= :now
            """, artifactScopeParameters(projectId, taskUuid, artifactUuid, now)
            .addValue("rowVersion", expectedRowVersion));
        if (updated != 1) {
            throw artifactVersionConflict();
        }
    }

    @Override
    public void markCleaned(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long expectedRowVersion,
        Instant now
    ) {
        requireArtifactScope(projectId, taskUuid, artifactUuid, now);
        if (expectedRowVersion < 0L) {
            throw new IllegalArgumentException("expectedRowVersion must not be negative");
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_artifacts artifact
            JOIN data_collaboration_file_tasks task
              ON task.project_id = artifact.project_id
             AND task.id = artifact.task_id
               SET artifact.state = 'CLEANED',
                   artifact.cleaned_at = :now,
                   artifact.row_version = artifact.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND task.task_type = 'ZIP'
               AND task.state IN ('CANCELLED', 'EXPIRED')
               AND artifact.artifact_uuid = :artifactUuid
               AND artifact.state = 'CLEANUP_PENDING'
               AND artifact.row_version = :rowVersion
            """, artifactScopeParameters(projectId, taskUuid, artifactUuid, now)
            .addValue("rowVersion", expectedRowVersion));
        if (updated != 1) {
            throw artifactVersionConflict();
        }
    }

    private static MapSqlParameterSource leaseParameters(FileTaskStore.TaskLease lease) {
        return new MapSqlParameterSource()
            .addValue("taskId", lease.databaseId())
            .addValue("projectId", lease.projectId())
            .addValue("leaseOwner", lease.leaseOwner())
            .addValue("leaseEpoch", lease.leaseEpoch())
            .addValue("leaseToken", lease.leaseToken());
    }

    private static MapSqlParameterSource artifactScopeParameters(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        Instant now
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskUuid", taskUuid.toString())
            .addValue("artifactUuid", artifactUuid.toString())
            .addValue("now", Timestamp.from(now));
    }

    private static MapSqlParameterSource taskScopeParameters(
        long projectId,
        UUID taskUuid,
        Instant now
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskUuid", taskUuid.toString())
            .addValue("now", Timestamp.from(now));
    }

    private static void requireArtifactScope(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        Instant now
    ) {
        if (projectId <= 0L) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        Objects.requireNonNull(taskUuid, "taskUuid");
        Objects.requireNonNull(artifactUuid, "artifactUuid");
        Objects.requireNonNull(now, "now");
    }

    private static void requireTaskScope(long projectId, UUID taskUuid, Instant now) {
        if (projectId <= 0L) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        Objects.requireNonNull(taskUuid, "taskUuid");
        Objects.requireNonNull(now, "now");
    }

    private static BusinessException staleLease() {
        return new BusinessException(
            "FILE_TASK_STALE_LEASE",
            "The file task lease is no longer current.",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException artifactNotReady() {
        return new BusinessException(
            "FILE_TASK_ARTIFACT_NOT_READY",
            "The ZIP artifact is unavailable or has expired.",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException artifactVersionConflict() {
        return new BusinessException(
            "FILE_TASK_ARTIFACT_VERSION_CONFLICT",
            "The ZIP artifact changed before this operation could be applied.",
            HttpStatus.CONFLICT
        );
    }

    private static void requireTicketDigest(String ticketDigest) {
        if (ticketDigest == null || !ticketDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("ticketDigest must be a lowercase SHA-256 digest");
        }
    }

    private record TicketClaim(long ticketId, long rowVersion, DownloadGrant grant) {
    }
}
