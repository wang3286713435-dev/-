package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BimWorkerSucceededBindingMaintenanceRepository {

    private static final Duration HEARTBEAT_STALE_AFTER = Duration.ofMinutes(5);

    private final NamedParameterJdbcTemplate jdbc;

    public BimWorkerSucceededBindingMaintenanceRepository(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = jdbc;
    }

    public RepairResult revoke(RepairCommand command, Instant now) {
        MapSqlParameterSource parameters = command.parameters()
            .addValue("now", now)
            .addValue("heartbeatStaleBefore", now.minus(HEARTBEAT_STALE_AFTER))
            .addValue("reason", BimWorkerSucceededBindingMaintenancePolicy.REASON);
        ExistingEvent replay = findEvent(command.idempotencyKey());
        if (replay != null) {
            replay.requireExact(command);
            requireReplayState(parameters);
            return new RepairResult(command.bindingId(), false, "REVOKED");
        }

        LockedBinding binding = lockBinding(parameters);
        PublicationEvidence evidence = lockPublicationEvidence(parameters);
        replay = findEvent(command.idempotencyKey());
        if (replay != null) {
            replay.requireExact(command);
            requireReplayState(parameters);
            return new RepairResult(command.bindingId(), false, "REVOKED");
        }

        var decision = BimWorkerSucceededBindingMaintenancePolicy.decide(
            binding.snapshot(command, evidence, now)
        );
        if (decision == BimWorkerSucceededBindingMaintenancePolicy.Decision.ALREADY_REVOKED) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance rejected: revocation audit event is missing"
            );
        }

        int changed = jdbc.update("""
            UPDATE visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_lw_attempts attempt
              ON attempt.job_id = binding.job_id
             AND attempt.id = binding.attempt_id
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
            SET binding.state = 'REVOKED',
                binding.revoked_at = :now,
                binding.revocation_reason_code = :reason,
                binding.row_version = binding.row_version + 1
            WHERE binding.id = :bindingId
              AND binding.project_id = :projectId
              AND binding.job_id = :jobId
              AND binding.attempt_id = :attemptId
              AND binding.row_version = :rowVersion
              AND binding.state = 'ACTIVE'
              AND binding.lease_expires_at <= :now
              AND attempt.status = 'SUCCEEDED'
              AND node.status = 'PAUSED'
              AND (
                  node.last_seen_at IS NULL
                  OR node.last_seen_at <= :heartbeatStaleBefore
              )
              AND 1 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_lw_artifact_sets artifact
                  WHERE artifact.job_id = binding.job_id
                    AND artifact.attempt_id = binding.attempt_id
                    AND artifact.status = 'READY'
              )
              AND 8 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_lw_artifact_slots slot
                  JOIN visualization_bim_lw_artifact_sets artifact
                    ON artifact.id = slot.artifact_set_id
                  WHERE artifact.job_id = binding.job_id
                    AND artifact.attempt_id = binding.attempt_id
                    AND slot.verification_status = 'VERIFIED'
              )
              AND 1 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_lw_ready_pointers pointer
                  JOIN visualization_bim_lw_artifact_sets artifact
                    ON artifact.id = pointer.current_artifact_set_id
                  WHERE artifact.job_id = binding.job_id
                    AND artifact.attempt_id = binding.attempt_id
              )
              AND 1 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_worker_upload_sessions upload
                  WHERE upload.binding_id = binding.id
                    AND upload.job_id = binding.job_id
                    AND upload.attempt_id = binding.attempt_id
                    AND upload.state = 'ACCEPTED'
              )
              AND 9 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_worker_upload_members member
                  JOIN visualization_bim_worker_upload_sessions upload
                    ON upload.id = member.session_id
                  WHERE upload.binding_id = binding.id
                    AND upload.job_id = binding.job_id
                    AND upload.attempt_id = binding.attempt_id
                    AND member.state = 'VERIFIED'
              )
              AND 1 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_worker_upload_publications publication
                  JOIN visualization_bim_worker_upload_sessions upload
                    ON upload.id = publication.session_id
                  JOIN visualization_bim_lw_artifact_sets artifact
                    ON artifact.id = publication.artifact_set_id
                   AND artifact.job_id = publication.job_id
                   AND artifact.attempt_id = publication.attempt_id
                  WHERE upload.binding_id = binding.id
                    AND publication.job_id = binding.job_id
                    AND publication.attempt_id = binding.attempt_id
                    AND publication.state = 'ACCEPTED'
                    AND artifact.status = 'READY'
              )
            """, parameters);
        if (changed != 1) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance lost its locked evidence"
            );
        }
        insertEvent(parameters);
        return new RepairResult(command.bindingId(), true, "REVOKED");
    }

    private ExistingEvent findEvent(String idempotencyKey) {
        try {
            return jdbc.queryForObject("""
                SELECT binding_id, project_id, job_id, attempt_id,
                       expected_row_version, reason_code
                FROM visualization_bim_worker_binding_maintenance_events
                WHERE idempotency_key = :idempotencyKey
                """, new MapSqlParameterSource("idempotencyKey", idempotencyKey),
                (row, rowNumber) -> new ExistingEvent(
                    row.getLong("binding_id"), row.getLong("project_id"),
                    row.getLong("job_id"), row.getLong("attempt_id"),
                    row.getLong("expected_row_version"),
                    row.getString("reason_code")
                ));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private LockedBinding lockBinding(MapSqlParameterSource parameters) {
        try {
            return jdbc.queryForObject("""
                SELECT binding.id AS binding_id,
                       binding.project_id,
                       binding.job_id,
                       binding.attempt_id,
                       binding.row_version,
                       binding.state,
                       binding.revocation_reason_code,
                       binding.lease_expires_at,
                       attempt.status AS attempt_status,
                       node.status AS node_status,
                       node.last_seen_at AS node_last_seen_at
                FROM visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.job_id = binding.job_id
                 AND attempt.id = binding.attempt_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                WHERE binding.id = :bindingId
                  AND binding.project_id = :projectId
                  AND binding.job_id = :jobId
                  AND binding.attempt_id = :attemptId
                FOR UPDATE
                """, parameters, (row, rowNumber) -> new LockedBinding(
                    row.getLong("binding_id"), row.getLong("project_id"),
                    row.getLong("job_id"), row.getLong("attempt_id"),
                    row.getLong("row_version"), row.getString("state"),
                    row.getString("revocation_reason_code"),
                    row.getString("attempt_status"),
                    row.getTimestamp("lease_expires_at").toInstant(),
                    row.getString("node_status"),
                    instant(row.getTimestamp("node_last_seen_at"))
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance rejected: exact binding does not exist",
                exception
            );
        }
    }

    private PublicationEvidence lockPublicationEvidence(
        MapSqlParameterSource parameters
    ) {
        List<ArtifactRow> artifacts = jdbc.query("""
            SELECT id, status
            FROM visualization_bim_lw_artifact_sets
            WHERE job_id = :jobId AND attempt_id = :attemptId
            FOR UPDATE
            """, parameters, (row, rowNumber) -> new ArtifactRow(
                row.getLong("id"), row.getString("status")
            ));
        long artifactSetId = artifacts.size() == 1 ? artifacts.getFirst().id() : -1L;
        MapSqlParameterSource scoped = parameters.addValue("artifactSetId", artifactSetId);
        List<String> slots = jdbc.queryForList("""
            SELECT verification_status
            FROM visualization_bim_lw_artifact_slots
            WHERE artifact_set_id = :artifactSetId
            FOR UPDATE
            """, scoped, String.class);
        List<Long> pointers = jdbc.queryForList("""
            SELECT id
            FROM visualization_bim_lw_ready_pointers
            WHERE current_artifact_set_id = :artifactSetId
            FOR UPDATE
            """, scoped, Long.class);
        List<UploadSessionRow> sessions = jdbc.query("""
            SELECT id, state
            FROM visualization_bim_worker_upload_sessions
            WHERE binding_id = :bindingId
              AND job_id = :jobId
              AND attempt_id = :attemptId
              AND project_id = :projectId
            FOR UPDATE
            """, scoped, (row, rowNumber) -> new UploadSessionRow(
                row.getLong("id"), row.getString("state")
            ));
        List<String> members = jdbc.queryForList("""
            SELECT member.state
            FROM visualization_bim_worker_upload_members member
            JOIN visualization_bim_worker_upload_sessions upload
              ON upload.id = member.session_id
            WHERE upload.binding_id = :bindingId
              AND upload.job_id = :jobId
              AND upload.attempt_id = :attemptId
              AND upload.project_id = :projectId
            FOR UPDATE
            """, scoped, String.class);
        List<PublicationRow> publications = jdbc.query("""
            SELECT publication.state, publication.artifact_set_id
            FROM visualization_bim_worker_upload_publications publication
            JOIN visualization_bim_worker_upload_sessions upload
              ON upload.id = publication.session_id
            WHERE upload.binding_id = :bindingId
              AND publication.job_id = :jobId
              AND publication.attempt_id = :attemptId
              AND publication.project_id = :projectId
            FOR UPDATE
            """, scoped, (row, rowNumber) -> new PublicationRow(
                row.getString("state"),
                row.getObject("artifact_set_id", Long.class)
            ));
        return new PublicationEvidence(
            artifacts.size(), countArtifacts(artifacts, "READY"),
            slots.size(), countStrings(slots, "VERIFIED"), pointers.size(),
            sessions.size(), countSessions(sessions, "ACCEPTED"),
            members.size(), countStrings(members, "VERIFIED"),
            publications.size(), countAcceptedPublications(
                publications, artifactSetId
            )
        );
    }

    private void requireReplayState(MapSqlParameterSource parameters) {
        String state;
        try {
            state = jdbc.queryForObject("""
                SELECT CONCAT(state, ':', COALESCE(revocation_reason_code, ''))
                FROM visualization_bim_worker_attempt_bindings
                WHERE id = :bindingId
                  AND project_id = :projectId
                  AND job_id = :jobId
                  AND attempt_id = :attemptId
                FOR UPDATE
                """, parameters, String.class);
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance idempotent replay state mismatch",
                exception
            );
        }
        if (!(
            "REVOKED:" + BimWorkerSucceededBindingMaintenancePolicy.REASON
        ).equals(state)) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance idempotent replay state mismatch"
            );
        }
    }

    private void insertEvent(MapSqlParameterSource parameters) {
        int inserted = jdbc.update("""
            INSERT INTO visualization_bim_worker_binding_maintenance_events (
                binding_id, job_id, attempt_id, project_id,
                expected_row_version,
                from_state, to_state, reason_code, idempotency_key, occurred_at
            ) VALUES (
                :bindingId, :jobId, :attemptId, :projectId,
                :rowVersion,
                'ACTIVE', 'REVOKED', :reason, :idempotencyKey, :now
            )
            """, parameters);
        if (inserted != 1) {
            throw new IllegalStateException(
                "BIM worker succeeded binding maintenance audit event was not persisted"
            );
        }
    }

    private static int countArtifacts(List<ArtifactRow> rows, String state) {
        return (int) rows.stream().filter(row -> state.equals(row.status())).count();
    }

    private static int countSessions(List<UploadSessionRow> rows, String state) {
        return (int) rows.stream().filter(row -> state.equals(row.state())).count();
    }

    private static int countStrings(List<String> rows, String value) {
        return (int) rows.stream().filter(value::equals).count();
    }

    private static int countAcceptedPublications(
        List<PublicationRow> rows,
        long artifactSetId
    ) {
        return (int) rows.stream()
            .filter(row -> "ACCEPTED".equals(row.state()))
            .filter(row -> Objects.equals(row.artifactSetId(), artifactSetId))
            .count();
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record RepairCommand(
        long bindingId,
        long projectId,
        long jobId,
        long attemptId,
        long rowVersion,
        String idempotencyKey
    ) {
        public RepairCommand {
            if (bindingId <= 0 || projectId <= 0 || jobId <= 0
                || attemptId <= 0 || rowVersion < 0) {
                throw new IllegalArgumentException("Exact binding identities are required");
            }
            if (idempotencyKey == null || !idempotencyKey.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("A SHA-256 idempotency key is required");
            }
        }

        MapSqlParameterSource parameters() {
            return new MapSqlParameterSource()
                .addValue("bindingId", bindingId)
                .addValue("projectId", projectId)
                .addValue("jobId", jobId)
                .addValue("attemptId", attemptId)
                .addValue("rowVersion", rowVersion)
                .addValue("idempotencyKey", idempotencyKey);
        }
    }

    public record RepairResult(long bindingId, boolean changed, String state) {
    }

    private record LockedBinding(
        long bindingId,
        long projectId,
        long jobId,
        long attemptId,
        long rowVersion,
        String state,
        String reason,
        String attemptStatus,
        Instant leaseExpiresAt,
        String nodeStatus,
        Instant nodeLastSeenAt
    ) {
        BimWorkerSucceededBindingMaintenancePolicy.Snapshot snapshot(
            RepairCommand command,
            PublicationEvidence evidence,
            Instant now
        ) {
            return new BimWorkerSucceededBindingMaintenancePolicy.Snapshot(
                command.bindingId(), command.projectId(), command.jobId(),
                command.attemptId(), command.rowVersion(), bindingId, projectId,
                jobId, attemptId, rowVersion, state, reason, attemptStatus,
                leaseExpiresAt, nodeStatus, nodeLastSeenAt,
                evidence.artifactCount(), evidence.readyArtifactCount(),
                evidence.artifactSlotCount(), evidence.verifiedArtifactSlotCount(),
                evidence.readyPointerCount(), evidence.uploadSessionCount(),
                evidence.acceptedUploadSessionCount(), evidence.uploadMemberCount(),
                evidence.verifiedUploadMemberCount(), evidence.publicationCount(),
                evidence.acceptedPublicationCount(), now
            );
        }
    }

    private record PublicationEvidence(
        int artifactCount,
        int readyArtifactCount,
        int artifactSlotCount,
        int verifiedArtifactSlotCount,
        int readyPointerCount,
        int uploadSessionCount,
        int acceptedUploadSessionCount,
        int uploadMemberCount,
        int verifiedUploadMemberCount,
        int publicationCount,
        int acceptedPublicationCount
    ) {
    }

    private record ArtifactRow(long id, String status) {
    }

    private record UploadSessionRow(long id, String state) {
    }

    private record PublicationRow(String state, Long artifactSetId) {
    }

    private record ExistingEvent(
        long bindingId,
        long projectId,
        long jobId,
        long attemptId,
        long expectedRowVersion,
        String reason
    ) {
        void requireExact(RepairCommand command) {
            if (bindingId != command.bindingId() || projectId != command.projectId()
                || jobId != command.jobId() || attemptId != command.attemptId()
                || expectedRowVersion != command.rowVersion()
                || !BimWorkerSucceededBindingMaintenancePolicy.REASON.equals(reason)) {
                throw new IllegalStateException(
                    "BIM worker succeeded binding maintenance idempotency scope mismatch"
                );
            }
        }
    }
}
