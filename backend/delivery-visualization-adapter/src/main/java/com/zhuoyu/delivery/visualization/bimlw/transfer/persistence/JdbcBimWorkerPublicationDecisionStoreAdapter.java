package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Cross-process CAS lease for one verified remote artifact publication. */
public final class JdbcBimWorkerPublicationDecisionStoreAdapter
    implements BimWorkerPublicationDecisionStorePort {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TransactionTemplate participatingTransactions;
    private final Supplier<String> reservationHandles;

    public JdbcBimWorkerPublicationDecisionStoreAdapter(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager
    ) {
        this(jdbc, transactionManager, secureReservationHandles());
    }

    public JdbcBimWorkerPublicationDecisionStoreAdapter(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        Supplier<String> reservationHandles
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.reservationHandles = Objects.requireNonNull(
            reservationHandles,
            "reservationHandles"
        );
        TransactionTemplate template = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager")
        );
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.transactions = template;
        TransactionTemplate participating = new TransactionTemplate(
            transactionManager
        );
        participating.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRED
        );
        participating.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.participatingTransactions = participating;
    }

    @Override
    public Reservation reserve(ReserveCommand command) {
        ReserveCommand safe = Objects.requireNonNull(command, "command");
        return Objects.requireNonNull(transactions.execute(status -> {
            Row row = find(safe.commandHandle(), true);
            if (row == null || !sameCandidate(row, safe)) {
                return conflict(row, safe);
            }
            if (readyEvidenceMayReconcile(row)) {
                ReadyEvidence evidence = findReadyEvidence(row.sessionId());
                if (evidence != null) {
                    Row reconciled = reconcileAccepted(
                        row,
                        evidence,
                        safe.reservedAt()
                    );
                    return terminal(
                        reconciled,
                        ReservationState.ACCEPTED
                    );
                }
            }
            if (row.state() == DecisionState.ACCEPTED) {
                return terminal(row, ReservationState.ACCEPTED);
            }
            if (row.state() == DecisionState.REJECTED) {
                return terminal(row, ReservationState.REJECTED);
            }
            if (row.state() == DecisionState.PENDING
                && row.reservationHandle() != null
                && row.reservationExpiresAt().isAfter(safe.reservedAt())) {
                return terminal(row, ReservationState.IN_PROGRESS);
            }
            String reservationHandle = Objects.requireNonNull(
                reservationHandles.get(),
                "reservation handle"
            );
            int updated = jdbc.update(
                """
                UPDATE visualization_bim_worker_upload_publications
                SET state = 'PENDING',
                    publisher_handle = :publisherHandle,
                    reservation_handle = :reservationHandle,
                    reservation_expires_at = :reservationExpiresAt,
                    safe_reason_code = 'PUBLICATION_RESERVED',
                    decided_at = NULL,
                    reconcile_count = reconcile_count
                        + CASE WHEN state = 'OUTCOME_UNKNOWN' THEN 1 ELSE 0 END,
                    row_version = row_version + 1
                WHERE session_id = :sessionId
                  AND row_version = :rowVersion
                  AND state IN ('PENDING', 'OUTCOME_UNKNOWN')
                """,
                Map.of(
                    "publisherHandle", safe.publisherHandle(),
                    "reservationHandle", reservationHandle,
                    "reservationExpiresAt", safe.reservationExpiresAt(),
                    "sessionId", row.sessionId(),
                    "rowVersion", row.rowVersion()
                )
            );
            if (updated != 1) throw stale();
            if (row.state() == DecisionState.OUTCOME_UNKNOWN) {
                resumeUploadSession(row.sessionId());
            }
            return new Reservation(
                row.commandHandle(), row.batchHandle(),
                row.semanticCandidateDigest(), ReservationState.ACQUIRED,
                reservationHandle
            );
        }), "publication reservation");
    }

    @Override
    public ReservationLease renew(LeaseRenewal command) {
        LeaseRenewal safe = Objects.requireNonNull(command, "command");
        return Objects.requireNonNull(transactions.execute(status -> {
            Row row = find(safe.commandHandle(), true);
            if (row == null
                || !row.batchHandle().equals(safe.batchHandle())
                || !row.semanticCandidateDigest().equals(
                    safe.semanticCandidateDigest()
                )
                || row.state() != DecisionState.PENDING
                || !Objects.equals(
                    row.publisherHandle(), safe.publisherHandle()
                )
                || !Objects.equals(
                    row.reservationHandle(), safe.reservationHandle()
                )
                || row.reservationExpiresAt() == null
                || !row.reservationExpiresAt().isAfter(safe.renewedAt())) {
                throw conflict();
            }
            int updated = jdbc.update(
                """
                UPDATE visualization_bim_worker_upload_publications
                SET reservation_expires_at = :reservationExpiresAt,
                    row_version = row_version + 1
                WHERE session_id = :sessionId
                  AND row_version = :rowVersion
                  AND state = 'PENDING'
                  AND batch_handle = :batchHandle
                  AND semantic_candidate_digest = :semanticCandidateDigest
                  AND publisher_handle = :publisherHandle
                  AND reservation_handle = :reservationHandle
                  AND reservation_expires_at > :renewedAt
                """,
                new MapSqlParameterSource()
                    .addValue(
                        "reservationExpiresAt",
                        safe.reservationExpiresAt()
                    )
                    .addValue("sessionId", row.sessionId())
                    .addValue("rowVersion", row.rowVersion())
                    .addValue("batchHandle", safe.batchHandle())
                    .addValue(
                        "semanticCandidateDigest",
                        safe.semanticCandidateDigest()
                    )
                    .addValue("publisherHandle", safe.publisherHandle())
                    .addValue("reservationHandle", safe.reservationHandle())
                    .addValue("renewedAt", safe.renewedAt())
            );
            if (updated != 1) throw stale();
            return new ReservationLease(
                safe.commandHandle(),
                safe.batchHandle(),
                safe.semanticCandidateDigest(),
                safe.publisherHandle(),
                safe.reservationHandle(),
                safe.reservationExpiresAt()
            );
        }), "publication reservation renewal");
    }

    @Override
    public Optional<Decision> resolve(ResolveQuery query) {
        ResolveQuery safe = Objects.requireNonNull(query, "query");
        Row row = find(safe.commandHandle(), false);
        return row == null || !row.batchHandle().equals(safe.batchHandle())
            ? Optional.empty()
            : Optional.of(decision(row));
    }

    @Override
    public Optional<Decision> reconcile(
        ResolveQuery query,
        Instant reconciledAt
    ) {
        ResolveQuery safe = Objects.requireNonNull(query, "query");
        Instant now = Objects.requireNonNull(reconciledAt, "reconciledAt");
        return Objects.requireNonNull(transactions.execute(status -> {
            Row row = find(safe.commandHandle(), true);
            if (row == null || !row.batchHandle().equals(safe.batchHandle())) {
                return Optional.empty();
            }
            if (readyEvidenceMayReconcile(row)) {
                ReadyEvidence evidence = findReadyEvidence(row.sessionId());
                if (evidence != null) {
                    row = reconcileAccepted(row, evidence, now);
                }
            }
            return Optional.of(decision(row));
        }), "publication reconciliation");
    }

    @Override
    public Optional<Decision> reconcileAttempt(
        AttemptResolveQuery query,
        Instant reconciledAt
    ) {
        AttemptResolveQuery safe = Objects.requireNonNull(query, "query");
        Instant now = Objects.requireNonNull(reconciledAt, "reconciledAt");
        return Objects.requireNonNull(participatingTransactions.execute(status -> {
            Row row = findByAttempt(safe, true);
            if (row == null) return Optional.empty();
            if (readyEvidenceMayReconcile(row)) {
                ReadyEvidence evidence = findReadyEvidence(row.sessionId());
                if (evidence != null) {
                    row = reconcileAccepted(row, evidence, now);
                }
            }
            return Optional.of(decision(row));
        }), "attempt publication reconciliation");
    }

    @Override
    public Decision accepted(Transition command) {
        Transition safe = Objects.requireNonNull(command, "command");
        return Objects.requireNonNull(transactions.execute(status -> {
            Row row = find(safe.commandHandle(), true);
            requireExactCandidate(row, safe);
            if (row.state() == DecisionState.ACCEPTED) {
                return decision(row);
            }
            if (row.state() != DecisionState.PENDING
                || !Objects.equals(
                    row.publisherHandle(), safe.publisherHandle()
                )
                || !Objects.equals(
                    row.reservationHandle(), safe.reservationHandle()
                )
                || row.reservationExpiresAt() == null
                || !row.reservationExpiresAt().isAfter(safe.decidedAt())) {
                throw conflict();
            }
            ReadyEvidence evidence = findReadyEvidence(row.sessionId());
            if (evidence == null) {
                throw new IllegalStateException(
                    "publication READY evidence is not durable"
                );
            }
            String publicationHandle = publicationHandle(row);
            int updated = jdbc.update(
                """
                UPDATE visualization_bim_worker_upload_publications
                SET state = 'ACCEPTED',
                    publication_handle = :publicationHandle,
                    artifact_set_id = :artifactSetId,
                    reservation_handle = NULL,
                    reservation_expires_at = NULL,
                    safe_reason_code = :safeReasonCode,
                    last_error_code = NULL,
                    decided_at = :decidedAt,
                    row_version = row_version + 1
                WHERE session_id = :sessionId
                  AND row_version = :rowVersion
                  AND state = 'PENDING'
                  AND publisher_handle = :publisherHandle
                  AND reservation_handle = :reservationHandle
                  AND reservation_expires_at > :decidedAt
                """,
                new MapSqlParameterSource()
                    .addValue("publicationHandle", publicationHandle)
                    .addValue("artifactSetId", evidence.artifactSetId())
                    .addValue("safeReasonCode", safe.safeReasonCode())
                    .addValue("decidedAt", safe.decidedAt())
                    .addValue("sessionId", row.sessionId())
                    .addValue("rowVersion", row.rowVersion())
                    .addValue("publisherHandle", safe.publisherHandle())
                    .addValue("reservationHandle", safe.reservationHandle())
            );
            if (updated != 1) throw stale();
            transitionUploadSession(row.sessionId(), DecisionState.ACCEPTED);
            return decision(Objects.requireNonNull(
                find(safe.commandHandle(), true),
                "publication decision"
            ));
        }), "accepted publication decision");
    }

    @Override
    public Decision rejected(Transition command) {
        return transition(command, DecisionState.REJECTED);
    }

    @Override
    public Decision outcomeUnknown(Transition command) {
        return transition(command, DecisionState.OUTCOME_UNKNOWN);
    }

    private Decision transition(Transition command, DecisionState next) {
        Transition safe = Objects.requireNonNull(command, "command");
        return Objects.requireNonNull(transactions.execute(status -> {
            Row row = find(safe.commandHandle(), true);
            if (row == null
                || !row.batchHandle().equals(safe.batchHandle())
                || !row.semanticCandidateDigest().equals(
                    safe.semanticCandidateDigest()
                )) {
                throw conflict();
            }
            if (row.state() == next
                && row.safeReasonCode().equals(safe.safeReasonCode())) {
                return decision(row);
            }
            if (row.state() != DecisionState.PENDING
                || !Objects.equals(
                    row.publisherHandle(), safe.publisherHandle()
                )
                || !Objects.equals(
                    row.reservationHandle(), safe.reservationHandle()
                )
                || row.reservationExpiresAt() == null
                || !row.reservationExpiresAt().isAfter(safe.decidedAt())) {
                throw conflict();
            }
            int updated = jdbc.update(
                """
                UPDATE visualization_bim_worker_upload_publications
                SET state = :state,
                    reservation_handle = NULL,
                    reservation_expires_at = NULL,
                    safe_reason_code = :safeReasonCode,
                    last_error_code = CASE
                        WHEN :state = 'ACCEPTED' THEN NULL
                        WHEN :state = 'REJECTED' THEN 'PUBLICATION_REJECTED'
                        ELSE 'PUBLICATION_OUTCOME_UNKNOWN'
                    END,
                    decided_at = :decidedAt,
                    reconcile_count = reconcile_count
                        + CASE WHEN :state = 'OUTCOME_UNKNOWN' THEN 1 ELSE 0 END,
                    row_version = row_version + 1
                WHERE session_id = :sessionId
                  AND row_version = :rowVersion
                  AND state = 'PENDING'
                  AND publisher_handle = :publisherHandle
                  AND reservation_handle = :reservationHandle
                  AND reservation_expires_at > :decidedAt
                """,
                new MapSqlParameterSource()
                    .addValue("state", next.name())
                    .addValue("safeReasonCode", safe.safeReasonCode())
                    .addValue("decidedAt", safe.decidedAt())
                    .addValue("sessionId", row.sessionId())
                    .addValue("rowVersion", row.rowVersion())
                    .addValue("publisherHandle", safe.publisherHandle())
                    .addValue("reservationHandle", safe.reservationHandle())
            );
            if (updated != 1) throw stale();
            transitionUploadSession(row.sessionId(), next);
            return decision(Objects.requireNonNull(
                find(safe.commandHandle(), true),
                "publication decision"
            ));
        }), "publication decision");
    }

    private ReadyEvidence findReadyEvidence(long sessionId) {
        List<ReadyEvidence> evidence = jdbc.query(
            """
            SELECT artifact.id AS artifact_set_id,
                   artifact.artifact_set_digest
            FROM visualization_bim_worker_upload_publications remote
            JOIN visualization_bim_lw_jobs job
              ON job.id = remote.job_id
             AND job.project_id = remote.project_id
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.job_id = remote.job_id
             AND artifact.attempt_id = remote.attempt_id
             AND artifact.project_id = remote.project_id
             AND artifact.model_id = job.model_id
             AND artifact.file_id = job.file_id
             AND artifact.revision_id = job.revision_id
             AND artifact.source_object_version_id =
                 job.source_object_version_id
             AND artifact.desired_profile = job.desired_profile
             AND artifact.status = 'READY'
            JOIN visualization_bim_lw_ready_pointers ready
              ON ready.project_id = artifact.project_id
             AND ready.model_id = artifact.model_id
             AND ready.file_id = artifact.file_id
             AND ready.revision_id = artifact.revision_id
             AND ready.source_object_version_id = artifact.source_object_version_id
             AND ready.desired_profile = artifact.desired_profile
             AND ready.readiness_level = 'VISUAL'
             AND ready.current_artifact_set_id = artifact.id
            JOIN visualization_bim_lw_outbox outbox
              ON outbox.artifact_set_id = artifact.id
             AND outbox.project_id = artifact.project_id
             AND outbox.model_id = artifact.model_id
             AND outbox.file_id = artifact.file_id
             AND outbox.revision_id = artifact.revision_id
             AND outbox.source_object_version_id = artifact.source_object_version_id
             AND outbox.desired_profile = artifact.desired_profile
             AND outbox.event_type = 'BIM_VISUAL_READY'
            WHERE remote.session_id = :sessionId
              AND (
                (
                  outbox.idempotency_key = remote.command_handle
                  AND EXISTS (
                    SELECT 1
                    FROM visualization_bim_lw_attempt_artifact_batches batch
                    WHERE batch.job_id = remote.job_id
                      AND batch.attempt_id = remote.attempt_id
                      AND batch.batch_handle = remote.batch_handle
                      AND batch.idempotency_key = remote.command_handle
                  )
                )
                OR (
                  (
                    SELECT COUNT(*)
                    FROM visualization_bim_worker_upload_members member
                    WHERE member.session_id = remote.session_id
                      AND member.slot_code <> 'CANDIDATE_MANIFEST'
                      AND member.state IN ('COMPLETE', 'VERIFIED')
                  ) = 8
                  AND (
                    SELECT COUNT(*)
                    FROM visualization_bim_lw_artifact_slots slot
                    WHERE slot.artifact_set_id = artifact.id
                      AND slot.verification_status = 'VERIFIED'
                  ) = 8
                  AND NOT EXISTS (
                    SELECT 1
                    FROM visualization_bim_worker_upload_members member
                    WHERE member.session_id = remote.session_id
                      AND member.slot_code <> 'CANDIDATE_MANIFEST'
                      AND NOT EXISTS (
                        SELECT 1
                        FROM visualization_bim_lw_artifact_slots slot
                        WHERE slot.artifact_set_id = artifact.id
                          AND slot.slot_code = member.slot_code
                          AND slot.size_bytes = member.declared_size_bytes
                          AND slot.checksum = member.declared_sha256
                          AND slot.verification_status = 'VERIFIED'
                      )
                  )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM visualization_bim_lw_artifact_slots slot
                    WHERE slot.artifact_set_id = artifact.id
                      AND NOT EXISTS (
                        SELECT 1
                        FROM visualization_bim_worker_upload_members member
                        WHERE member.session_id = remote.session_id
                          AND member.slot_code = slot.slot_code
                          AND member.slot_code <> 'CANDIDATE_MANIFEST'
                          AND member.declared_size_bytes = slot.size_bytes
                          AND member.declared_sha256 = slot.checksum
                          AND member.state IN ('COMPLETE', 'VERIFIED')
                      )
                  )
                )
              )
            FOR UPDATE
            """,
            Map.of("sessionId", sessionId),
            (result, index) -> new ReadyEvidence(
                result.getLong("artifact_set_id"),
                result.getString("artifact_set_digest")
            )
        );
        if (evidence.size() > 1) {
            throw new IllegalStateException(
                "publication READY evidence is not unique"
            );
        }
        return evidence.isEmpty() ? null : evidence.getFirst();
    }

    private Row reconcileAccepted(
        Row row,
        ReadyEvidence evidence,
        Instant decidedAt
    ) {
        String publicationHandle = publicationHandle(row);
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_publications
            SET state = 'ACCEPTED',
                publication_handle = :publicationHandle,
                artifact_set_id = :artifactSetId,
                reservation_handle = NULL,
                reservation_expires_at = NULL,
                safe_reason_code = 'REMOTE_READY_RECONCILED',
                last_error_code = NULL,
                decided_at = :decidedAt,
                reconcile_count = reconcile_count + 1,
                row_version = row_version + 1
            WHERE session_id = :sessionId
              AND row_version = :rowVersion
              AND (
                state IN ('PENDING', 'OUTCOME_UNKNOWN')
                OR (
                  state = 'REJECTED'
                  AND safe_reason_code = 'REMOTE_CANDIDATE_REJECTED'
                )
              )
            """,
            new MapSqlParameterSource()
                .addValue("publicationHandle", publicationHandle)
                .addValue("artifactSetId", evidence.artifactSetId())
                .addValue("decidedAt", decidedAt)
                .addValue("sessionId", row.sessionId())
                .addValue("rowVersion", row.rowVersion())
        );
        if (updated != 1) throw stale();
        reconcileUploadSession(row.sessionId());
        return Objects.requireNonNull(
            find(row.commandHandle(), true),
            "reconciled publication decision"
        );
    }

    private void reconcileUploadSession(long sessionId) {
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_sessions
            SET state = 'ACCEPTED', last_error_code = NULL,
                completed_at = COALESCE(completed_at, UTC_TIMESTAMP(6)),
                row_version = row_version + 1
            WHERE id = :sessionId
              AND (
                state IN ('PUBLISHING', 'OUTCOME_UNKNOWN')
                OR (
                  state = 'REJECTED'
                  AND last_error_code = 'PUBLICATION_REJECTED'
                )
              )
            """,
            Map.of("sessionId", sessionId)
        );
        if (updated != 1) throw stale();
    }

    private static void requireExactCandidate(Row row, Transition safe) {
        if (row == null
            || !row.batchHandle().equals(safe.batchHandle())
            || !row.semanticCandidateDigest().equals(
                safe.semanticCandidateDigest()
            )) {
            throw conflict();
        }
    }

    private static String publicationHandle(Row row) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : List.of(
                row.commandHandle(),
                row.batchHandle(),
                row.semanticCandidateDigest()
            )) {
                digest.update(value.getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) '\n');
            }
            return "bimpublication_"
                + HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Row find(String commandHandle, boolean lock) {
        List<Row> rows = jdbc.query(
            """
            SELECT session_id, command_handle, batch_handle,
                   semantic_candidate_digest, state, publisher_handle,
                   reservation_handle, reservation_expires_at,
                   safe_reason_code, decided_at, updated_at, row_version
            FROM visualization_bim_worker_upload_publications
            WHERE command_handle = :commandHandle
            """ + (lock ? " FOR UPDATE" : ""),
            Map.of("commandHandle", commandHandle),
            (result, index) -> new Row(
                result.getLong("session_id"),
                result.getString("command_handle"),
                result.getString("batch_handle"),
                result.getString("semantic_candidate_digest"),
                DecisionState.valueOf(result.getString("state")),
                result.getString("publisher_handle"),
                result.getString("reservation_handle"),
                instant(result.getTimestamp("reservation_expires_at")),
                result.getString("safe_reason_code"),
                instant(result.getTimestamp("decided_at")),
                instant(result.getTimestamp("updated_at")),
                result.getLong("row_version")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException("duplicate publication command");
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Row findByAttempt(AttemptResolveQuery query, boolean lock) {
        List<Row> rows = jdbc.query(
            """
            SELECT publication.session_id, publication.command_handle,
                   publication.batch_handle,
                   publication.semantic_candidate_digest,
                   publication.state, publication.publisher_handle,
                   publication.reservation_handle,
                   publication.reservation_expires_at,
                   publication.safe_reason_code, publication.decided_at,
                   publication.updated_at, publication.row_version
            FROM visualization_bim_worker_upload_publications publication
            JOIN visualization_bim_worker_upload_sessions upload
              ON upload.id = publication.session_id
             AND upload.job_id = publication.job_id
             AND upload.attempt_id = publication.attempt_id
             AND upload.project_id = publication.project_id
            JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.id = upload.binding_id
             AND binding.job_id = upload.job_id
             AND binding.attempt_id = upload.attempt_id
             AND binding.project_id = upload.project_id
             AND binding.node_id = upload.node_id
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
            WHERE binding.attempt_handle = :attemptHandle
              AND node.node_handle = :nodeHandle
              AND node.status IN ('ACTIVE', 'PAUSED')
              AND node.revoked_at IS NULL
              AND binding.state = 'ACTIVE'
              AND binding.attempt_lease_epoch = :leaseEpoch
              AND binding.fencing_token_digest = :fenceDigest
            """ + (lock ? " FOR UPDATE" : ""),
            new MapSqlParameterSource()
                .addValue("attemptHandle", query.attemptHandle())
                .addValue("nodeHandle", query.authenticatedNodeId())
                .addValue("leaseEpoch", query.binding().leaseEpoch())
                .addValue(
                    "fenceDigest",
                    query.binding().fencingTokenDigest()
                ),
            (result, index) -> new Row(
                result.getLong("session_id"),
                result.getString("command_handle"),
                result.getString("batch_handle"),
                result.getString("semantic_candidate_digest"),
                DecisionState.valueOf(result.getString("state")),
                result.getString("publisher_handle"),
                result.getString("reservation_handle"),
                instant(result.getTimestamp("reservation_expires_at")),
                result.getString("safe_reason_code"),
                instant(result.getTimestamp("decided_at")),
                instant(result.getTimestamp("updated_at")),
                result.getLong("row_version")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException(
                "publication attempt identity is not unique"
            );
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void resumeUploadSession(long sessionId) {
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_sessions
            SET state = 'PUBLISHING', last_error_code = NULL,
                completed_at = NULL, row_version = row_version + 1
            WHERE id = :sessionId AND state = 'OUTCOME_UNKNOWN'
            """,
            Map.of("sessionId", sessionId)
        );
        if (updated != 1) throw stale();
    }

    private void transitionUploadSession(
        long sessionId,
        DecisionState next
    ) {
        String errorCode = switch (next) {
            case ACCEPTED, PENDING -> null;
            case REJECTED -> "PUBLICATION_REJECTED";
            case OUTCOME_UNKNOWN -> "PUBLICATION_OUTCOME_UNKNOWN";
        };
        boolean terminal = next == DecisionState.ACCEPTED
            || next == DecisionState.REJECTED;
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_sessions
            SET state = :state, last_error_code = :errorCode,
                completed_at = CASE WHEN :terminal
                    THEN UTC_TIMESTAMP(6) ELSE NULL END,
                row_version = row_version + 1
            WHERE id = :sessionId AND state = 'PUBLISHING'
            """,
            new MapSqlParameterSource()
                .addValue("state", next.name())
                .addValue("errorCode", errorCode)
                .addValue("terminal", terminal)
                .addValue("sessionId", sessionId)
        );
        if (updated != 1) throw stale();
    }

    private static Decision decision(Row row) {
        return new Decision(
            row.commandHandle(), row.batchHandle(),
            row.semanticCandidateDigest(), row.state(),
            row.safeReasonCode(),
            row.decidedAt() == null ? row.updatedAt() : row.decidedAt()
        );
    }

    private static boolean sameCandidate(Row row, ReserveCommand command) {
        return row.batchHandle().equals(command.batchHandle())
            && row.semanticCandidateDigest().equals(
                command.semanticCandidateDigest()
            );
    }

    private static boolean readyEvidenceMayReconcile(Row row) {
        return row.state() == DecisionState.PENDING
            || row.state() == DecisionState.OUTCOME_UNKNOWN
            || (
                row.state() == DecisionState.REJECTED
                && "REMOTE_CANDIDATE_REJECTED".equals(row.safeReasonCode())
            );
    }

    private static Reservation conflict(Row row, ReserveCommand command) {
        return new Reservation(
            row == null ? command.commandHandle() : row.commandHandle(),
            row == null ? command.batchHandle() : row.batchHandle(),
            row == null
                ? command.semanticCandidateDigest()
                : row.semanticCandidateDigest(),
            ReservationState.CONFLICT,
            null
        );
    }

    private static Reservation terminal(Row row, ReservationState state) {
        return new Reservation(
            row.commandHandle(), row.batchHandle(),
            row.semanticCandidateDigest(), state, null
        );
    }

    private static Supplier<String> secureReservationHandles() {
        SecureRandom random = new SecureRandom();
        return () -> {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            return "bimpubreservation_" + HexFormat.of().formatHex(bytes);
        };
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static IllegalStateException conflict() {
        return new IllegalStateException(
            "publication reservation is unavailable or stale"
        );
    }

    private static IllegalStateException stale() {
        return new IllegalStateException(
            "publication decision changed concurrently"
        );
    }

    private record Row(
        long sessionId,
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        DecisionState state,
        String publisherHandle,
        String reservationHandle,
        Instant reservationExpiresAt,
        String safeReasonCode,
        Instant decidedAt,
        Instant updatedAt,
        long rowVersion
    ) { }

    private record ReadyEvidence(
        long artifactSetId,
        String artifactSetDigest
    ) { }
}
