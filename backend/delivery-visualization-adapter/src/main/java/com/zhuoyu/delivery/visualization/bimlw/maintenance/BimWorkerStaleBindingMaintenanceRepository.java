package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.time.Instant;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BimWorkerStaleBindingMaintenanceRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public BimWorkerStaleBindingMaintenanceRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public RepairResult revoke(RepairCommand command, Instant now) {
        MapSqlParameterSource parameters = command.parameters().addValue("now", now);
        ExistingEvent replay = findEvent(command.idempotencyKey());
        if (replay != null) {
            replay.requireExact(command);
            requireReplayState(parameters);
            return new RepairResult(command.bindingId(), false, "REVOKED");
        }

        LockedBinding binding = lockBinding(parameters);
        CleanupAcknowledgement cleanup = lockLatestCleanupAcknowledgement(parameters);
        int artifactCount = lockArtifactSetRange(parameters);
        binding = binding.withEvidence(cleanup.result(), artifactCount);
        parameters
            .addValue("cleanupAckId", cleanup.id())
            .addValue("cleanupResult", cleanup.result())
            .addValue("attemptStatus", binding.attemptStatus());
        replay = findEvent(command.idempotencyKey());
        if (replay != null) {
            replay.requireExact(command);
            requireReplayState(parameters);
            return new RepairResult(command.bindingId(), false, "REVOKED");
        }
        var decision = BimWorkerStaleBindingMaintenancePolicy.decide(
            binding.snapshot(command, now)
        );
        if (decision == BimWorkerStaleBindingMaintenancePolicy.Decision.ALREADY_REVOKED) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance rejected: revocation audit event is missing"
            );
        }

        int changed = jdbc.update("""
            UPDATE visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_lw_attempts attempt
              ON attempt.job_id = binding.job_id
             AND attempt.id = binding.attempt_id
            SET state = 'REVOKED',
                revoked_at = :now,
                revocation_reason_code = :reason,
                binding.row_version = binding.row_version + 1
            WHERE binding.id = :bindingId
              AND binding.project_id = :projectId
              AND binding.job_id = :jobId
              AND binding.attempt_id = :attemptId
              AND binding.row_version = :rowVersion
              AND binding.state = 'ACTIVE'
              AND binding.lease_expires_at <= :now
              AND attempt.status = :attemptStatus
              AND EXISTS (
                  SELECT 1
                  FROM visualization_bim_worker_terminal_cleanup_acknowledgements ack
                  WHERE ack.id = :cleanupAckId
                    AND ack.binding_id = binding.id
                    AND ack.project_id = binding.project_id
                    AND ack.job_id = binding.job_id
                    AND ack.attempt_id = binding.attempt_id
                    AND ack.result = :cleanupResult
              )
              AND NOT EXISTS (
                  SELECT 1
                  FROM visualization_bim_lw_artifact_sets artifact_set
                  WHERE artifact_set.job_id = binding.job_id
                    AND artifact_set.attempt_id = binding.attempt_id
              )
            """, parameters.addValue("reason", BimWorkerStaleBindingMaintenancePolicy.REASON));
        if (changed != 1) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance lost its locked binding"
            );
        }
        insertEvent(parameters);
        return new RepairResult(command.bindingId(), true, "REVOKED");
    }

    private ExistingEvent findEvent(String idempotencyKey) {
        try {
            return jdbc.queryForObject("""
                SELECT binding_id, project_id, job_id, attempt_id,
                       expected_row_version
                FROM visualization_bim_worker_binding_maintenance_events
                WHERE idempotency_key = :idempotencyKey
                """, new MapSqlParameterSource("idempotencyKey", idempotencyKey),
                (row, rowNumber) -> new ExistingEvent(
                    row.getLong("binding_id"), row.getLong("project_id"),
                    row.getLong("job_id"), row.getLong("attempt_id"),
                    row.getLong("expected_row_version")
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
                       attempt.status AS attempt_status
                FROM visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.job_id = binding.job_id
                 AND attempt.id = binding.attempt_id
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
                    null, 0
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance rejected: exact binding does not exist",
                exception
            );
        }
    }

    private CleanupAcknowledgement lockLatestCleanupAcknowledgement(
        MapSqlParameterSource parameters
    ) {
        try {
            return jdbc.queryForObject("""
                SELECT id, result
                FROM visualization_bim_worker_terminal_cleanup_acknowledgements
                WHERE binding_id = :bindingId
                  AND project_id = :projectId
                  AND job_id = :jobId
                  AND attempt_id = :attemptId
                ORDER BY id DESC
                LIMIT 1
                FOR UPDATE
                """, parameters, (row, rowNumber) -> new CleanupAcknowledgement(
                    row.getLong("id"), row.getString("result")
                ));
        } catch (EmptyResultDataAccessException exception) {
            return new CleanupAcknowledgement(-1L, null);
        }
    }

    private int lockArtifactSetRange(MapSqlParameterSource parameters) {
        return jdbc.query("""
            SELECT id
            FROM visualization_bim_lw_artifact_sets
            WHERE job_id = :jobId
              AND attempt_id = :attemptId
            FOR UPDATE
            """, parameters, (row, rowNumber) -> row.getLong("id")).size();
    }

    private void requireReplayState(MapSqlParameterSource parameters) {
        String state;
        try {
            state = jdbc.queryForObject("""
                SELECT CONCAT(
                    state, ':', COALESCE(revocation_reason_code, '')
                )
                FROM visualization_bim_worker_attempt_bindings
                WHERE id = :bindingId
                  AND project_id = :projectId
                  AND job_id = :jobId
                  AND attempt_id = :attemptId
                FOR UPDATE
                """, parameters, String.class);
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance idempotent replay state mismatch",
                exception
            );
        }
        if (!("REVOKED:" + BimWorkerStaleBindingMaintenancePolicy.REASON).equals(state)) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance idempotent replay state mismatch"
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
            """, parameters.addValue("reason", BimWorkerStaleBindingMaintenancePolicy.REASON));
        if (inserted != 1) {
            throw new IllegalStateException(
                "BIM worker stale binding maintenance audit event was not persisted"
            );
        }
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
        String cleanupResult,
        int artifactCount
    ) {
        LockedBinding withEvidence(String result, int count) {
            return new LockedBinding(
                bindingId, projectId, jobId, attemptId, rowVersion, state,
                reason, attemptStatus, leaseExpiresAt, result, count
            );
        }

        BimWorkerStaleBindingMaintenancePolicy.Snapshot snapshot(
            RepairCommand command,
            Instant now
        ) {
            return new BimWorkerStaleBindingMaintenancePolicy.Snapshot(
                command.bindingId(), command.projectId(), command.jobId(),
                command.attemptId(), command.rowVersion(),
                bindingId, projectId, jobId, attemptId, rowVersion,
                state, reason, attemptStatus, leaseExpiresAt,
                cleanupResult, artifactCount, now
            );
        }
    }

    private record CleanupAcknowledgement(long id, String result) {
    }

    private record ExistingEvent(
        long bindingId,
        long projectId,
        long jobId,
        long attemptId,
        long expectedRowVersion
    ) {
        void requireExact(RepairCommand command) {
            if (bindingId != command.bindingId() || projectId != command.projectId()
                || jobId != command.jobId() || attemptId != command.attemptId()
                || expectedRowVersion != command.rowVersion()) {
                throw new IllegalStateException(
                    "BIM worker stale binding maintenance idempotency scope mismatch"
                );
            }
        }
    }
}
