package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupStorePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL CAS implementation for publication status and remote cleanup. */
public final class JdbcBimWorkerPublicationCleanupStoreAdapter
    implements BimWorkerPublicationCleanupStorePort {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TransactionTemplate participatingTransactions;
    private final BimWorkerOpaqueTokenDeriver tokens;
    private final Optional<BimWorkerPublicationDecisionStorePort> decisions;

    public JdbcBimWorkerPublicationCleanupStoreAdapter(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        this(jdbc, transactionManager, tokens, Optional.empty());
    }

    public JdbcBimWorkerPublicationCleanupStoreAdapter(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationDecisionStorePort decisions
    ) {
        this(
            jdbc,
            transactionManager,
            tokens,
            Optional.of(Objects.requireNonNull(decisions, "decisions"))
        );
    }

    private JdbcBimWorkerPublicationCleanupStoreAdapter(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        BimWorkerOpaqueTokenDeriver tokens,
        Optional<BimWorkerPublicationDecisionStorePort> decisions
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.decisions = Objects.requireNonNull(decisions, "decisions");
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
    public PublicationSnapshot status(StatusQuery query) {
        StatusQuery safe = Objects.requireNonNull(query, "query");
        return Objects.requireNonNull(transactions.execute(status -> {
            PublicationRow row = findPublication(
                safe.commandHandle(),
                safe.authenticatedNodeId(),
                safe.binding(),
                safe.now(),
                false
            );
            if (row == null) throw bindingMismatch();
            if (row.state() == RemoteState.ACCEPTED
                && (row.publicationHandle() == null
                    || row.artifactSetDigest() == null)) {
                throw failure(
                    BimWorkerErrorCode.PUBLICATION_NOT_READY,
                    "durable READY publication is unavailable"
                );
            }
            String publicationHandle = switch (row.state()) {
                case ACCEPTED -> row.publicationHandle();
                case OUTCOME_UNKNOWN -> deterministicPublicationHandle(row);
                case PENDING, REJECTED -> null;
            };
            return new PublicationSnapshot(
                row.binding(),
                row.state(),
                publicationHandle,
                row.batchHandle(),
                row.artifactSetDigest() == null
                    ? row.semanticCandidateDigest()
                    : row.artifactSetDigest(),
                row.safeReasonCode()
            );
        }), "publication status");
    }

    @Override
    public IssuedAuthorization issue(IssueCommand command) {
        IssueCommand safe = Objects.requireNonNull(command, "command");
        decisions.ifPresent(store -> store.reconcileAttempt(
            new BimWorkerPublicationDecisionStorePort.AttemptResolveQuery(
                safe.attemptHandle(),
                safe.authenticatedNodeId(),
                safe.binding()
            ),
            safe.issuedAt()
        ));
        return Objects.requireNonNull(participatingTransactions.execute(status -> {
            PublicationRow row = findAcceptedByAttempt(
                safe.attemptHandle(),
                safe.authenticatedNodeId(),
                safe.binding(),
                safe.issuedAt(),
                true
            );
            if (row == null) {
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                    "cleanup is not authorized for this publication"
                );
            }
            if (!safe.attemptHandle().equals(row.binding().attemptHandle())) {
                throw bindingMismatch();
            }
            AuthorizationRow existing = findAuthorizationByPublication(
                row.sessionId(),
                true
            );
            if (existing != null) {
                if (canRotateIssuedAuthorization(existing, row, safe)) {
                    return rotateIssuedAuthorization(existing, row, safe);
                }
                IssueCommand replay = new IssueCommand(
                    safe.attemptHandle(),
                    safe.authenticatedNodeId(),
                    safe.binding(),
                    existing.issuedRequestId(),
                    safe.issuedAt(),
                    safe.expiresAt()
                );
                String tokenIdentity = cleanupTokenIdentity(row, replay);
                String authorizationHandle = tokens.derive(
                    "bimcleanupauth_",
                    "CLEANUP_AUTHORIZATION",
                    tokenIdentity
                );
                String cleanupCredential = tokens.derive(
                    "bimcleanup_",
                    "CLEANUP_CREDENTIAL",
                    tokenIdentity
                );
                requireSameIssuedAuthorization(
                    existing,
                    row,
                    replay,
                    authorizationHandle,
                    cleanupCredential
                );
                return issued(
                    row,
                    authorizationHandle,
                    cleanupCredential,
                    existing.issuedAt(),
                    existing.expiresAt()
                );
            }
            String tokenIdentity = cleanupTokenIdentity(row, safe);
            String authorizationHandle = tokens.derive(
                "bimcleanupauth_",
                "CLEANUP_AUTHORIZATION",
                tokenIdentity
            );
            String cleanupCredential = tokens.derive(
                "bimcleanup_",
                "CLEANUP_CREDENTIAL",
                tokenIdentity
            );
            int inserted = jdbc.update(
                """
                INSERT INTO visualization_bim_worker_cleanup_authorizations (
                    publication_session_id, binding_id, job_id, attempt_id,
                    project_id, node_id, issued_request_id,
                    authorization_handle, cleanup_credential_hash,
                    publication_handle, batch_handle, artifact_set_digest,
                    state, issued_at, expires_at
                ) VALUES (
                    :sessionId, :bindingId, :jobId, :attemptId,
                    :projectId, :nodeId, :requestId,
                    :authorizationHandle, :credentialHash,
                    :publicationHandle, :batchHandle, :artifactSetDigest,
                    'ISSUED', :issuedAt, :expiresAt
                )
                """,
                new MapSqlParameterSource()
                    .addValue("sessionId", row.sessionId())
                    .addValue("bindingId", row.bindingId())
                    .addValue("jobId", row.jobId())
                    .addValue("attemptId", row.attemptId())
                    .addValue("projectId", row.projectId())
                    .addValue("nodeId", row.nodeId())
                    .addValue("requestId", safe.requestId())
                    .addValue(
                        "authorizationHandle",
                        authorizationHandle
                    )
                    .addValue(
                        "credentialHash",
                        sha256(cleanupCredential)
                    )
                    .addValue("publicationHandle", row.publicationHandle())
                    .addValue("batchHandle", row.batchHandle())
                    .addValue("artifactSetDigest", row.artifactSetDigest())
                    .addValue("issuedAt", safe.issuedAt())
                    .addValue("expiresAt", safe.expiresAt())
            );
            if (inserted != 1) throw concurrent();
            return issued(
                row,
                authorizationHandle,
                cleanupCredential,
                safe.issuedAt(),
                safe.expiresAt()
            );
        }), "cleanup authorization");
    }

    private boolean canRotateIssuedAuthorization(
        AuthorizationRow existing,
        PublicationRow publication,
        IssueCommand command
    ) {
        boolean terminallyUnused = (
            "ISSUED".equals(existing.state())
                || "EXPIRED".equals(existing.state())
            )
            && !existing.expiresAt().isAfter(command.issuedAt());
        return terminallyUnused
            && sameAuthorizationScope(existing, publication, command);
    }

    private IssuedAuthorization rotateIssuedAuthorization(
        AuthorizationRow existing,
        PublicationRow publication,
        IssueCommand command
    ) {
        String tokenIdentity = cleanupTokenIdentity(publication, command);
        String authorizationHandle = tokens.derive(
            "bimcleanupauth_",
            "CLEANUP_AUTHORIZATION",
            tokenIdentity
        );
        String cleanupCredential = tokens.derive(
            "bimcleanup_",
            "CLEANUP_CREDENTIAL",
            tokenIdentity
        );
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_cleanup_authorizations
            SET issued_request_id = :requestId,
                authorization_handle = :authorizationHandle,
                cleanup_credential_hash = :credentialHash,
                state = 'ISSUED', issued_at = :firstIssuedAt,
                expires_at = :expiresAt, acknowledged_at = NULL,
                row_version = row_version + 1
            WHERE id = :id AND row_version = :rowVersion
              AND state IN ('ISSUED', 'EXPIRED')
              AND expires_at <= :issuedAt
            """,
            new MapSqlParameterSource()
                .addValue("requestId", command.requestId())
                .addValue("authorizationHandle", authorizationHandle)
                .addValue("credentialHash", sha256(cleanupCredential))
                .addValue("firstIssuedAt", existing.firstIssuedAt())
                .addValue("issuedAt", command.issuedAt())
                .addValue("expiresAt", command.expiresAt())
                .addValue("id", existing.id())
                .addValue("rowVersion", existing.rowVersion())
        );
        if (updated != 1) throw concurrent();
        return issued(
            publication,
            authorizationHandle,
            cleanupCredential,
            existing.firstIssuedAt(),
            command.expiresAt()
        );
    }

    @Override
    public Acknowledgement acknowledge(AcknowledgeCommand command) {
        AcknowledgeCommand safe = Objects.requireNonNull(command, "command");
        return Objects.requireNonNull(transactions.execute(status -> {
            AuthorizationRow authorization = findAuthorization(
                safe.request().authorizationHandle(),
                true
            );
            if (authorization == null) {
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                    "cleanup authorization is invalid"
                );
            }
            if (!constantTimeCredentialMatch(
                authorization.credentialHash(),
                safe.request().cleanupCredential()
            )) {
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                    "cleanup authorization does not match"
                );
            }
            AcknowledgementRow existing = findAcknowledgement(
                safe.request().metadata().requestId()
            );
            requireAcknowledgementIdentity(
                safe,
                authorization,
                existing != null
            );
            if (existing != null) {
                if (!sameAcknowledgement(existing, authorization, safe)) {
                    throw failure(
                        BimWorkerErrorCode.CLEANUP_ACK_REPLAYED,
                        "cleanup acknowledgement request was reused"
                    );
                }
                if (existing.result()
                    != BimWorkerPublicationContracts.CleanupResult.FAILED) {
                    closeAttemptBinding(authorization, safe.receivedAt());
                }
                return new Acknowledgement(
                    authorization.authorizationHandle(),
                    existing.receiptHandle(),
                    existing.result()
                );
            }
            if (!"ISSUED".equals(authorization.state())) {
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                    "cleanup authorization is no longer active"
                );
            }
            if (!authorization.expiresAt().isAfter(safe.receivedAt())) {
                expireAuthorization(authorization, safe.receivedAt());
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_EXPIRED,
                    "cleanup authorization expired"
                );
            }
            if (!isStillCurrentReady(authorization)) {
                throw failure(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                    "published READY identity changed before cleanup"
                );
            }
            insertAcknowledgement(authorization, safe);
            if (safe.request().result()
                != BimWorkerPublicationContracts.CleanupResult.FAILED) {
                acknowledgeAuthorization(authorization, safe.receivedAt());
                closeAttemptBinding(authorization, safe.receivedAt());
            }
            return new Acknowledgement(
                authorization.authorizationHandle(),
                safe.receiptHandle(),
                safe.request().result()
            );
        }), "cleanup acknowledgement");
    }

    private PublicationRow findPublication(
        String commandHandle,
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        Instant now,
        boolean lock
    ) {
        return onePublication(
            publicationSelect()
                + " WHERE publication.command_handle = :commandHandle"
                + exactBindingWhere()
                + (lock ? " FOR UPDATE" : ""),
            exactBindingParameters(
                authenticatedNodeId,
                binding,
                now
            ).addValue("commandHandle", commandHandle)
        );
    }

    private PublicationRow findAcceptedByAttempt(
        String attemptHandle,
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        Instant now,
        boolean lock
    ) {
        String sql = publicationSelect()
            + readyEvidenceJoins()
            + " WHERE binding.attempt_handle = :attemptHandle"
            + exactBindingWhere()
            + " AND publication.state = 'ACCEPTED'"
            + " AND publication.publication_handle IS NOT NULL"
            + " AND artifact.status = 'READY'"
            + (lock ? " FOR UPDATE" : "");
        return onePublication(
            sql,
            exactBindingParameters(authenticatedNodeId, binding, now)
                .addValue("attemptHandle", attemptHandle)
        );
    }

    private String publicationSelect() {
        return """
            SELECT publication.session_id, publication.job_id,
                   publication.attempt_id, publication.project_id,
                   upload.binding_id, upload.node_id,
                   node.node_handle, binding.attempt_handle,
                   binding.attempt_lease_epoch,
                   binding.fencing_token_digest,
                   publication.command_handle, publication.batch_handle,
                   publication.semantic_candidate_digest,
                   publication.state, publication.publication_handle,
                   publication.artifact_set_id,
                   artifact.artifact_set_digest,
                   publication.safe_reason_code
            FROM visualization_bim_worker_upload_publications publication
            JOIN visualization_bim_worker_upload_sessions upload
              ON upload.id = publication.session_id
             AND upload.job_id = publication.job_id
             AND upload.attempt_id = publication.attempt_id
             AND upload.project_id = publication.project_id
             AND upload.command_handle = publication.command_handle
             AND upload.batch_handle = publication.batch_handle
            JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.id = upload.binding_id
             AND binding.job_id = upload.job_id
             AND binding.attempt_id = upload.attempt_id
             AND binding.project_id = upload.project_id
             AND binding.node_id = upload.node_id
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
            LEFT JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = publication.artifact_set_id
             AND artifact.job_id = publication.job_id
             AND artifact.attempt_id = publication.attempt_id
             AND artifact.project_id = publication.project_id
            """;
    }

    private static String readyEvidenceJoins() {
        return """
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
            """;
    }

    private static String exactBindingWhere() {
        // Publication reconciliation and cleanup are post-execution actions.
        // An expired lease must not strand a durably published Windows
        // workspace, but a revoked/superseded binding is still rejected.
        return """
             AND node.node_handle = :nodeHandle
             AND node.status IN ('ACTIVE', 'PAUSED')
             AND binding.attempt_handle = :bindingAttemptHandle
             AND binding.attempt_lease_epoch = :leaseEpoch
             AND binding.fencing_token_digest = :fencingTokenDigest
             AND binding.state = 'ACTIVE'
            """;
    }

    private static MapSqlParameterSource exactBindingParameters(
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        Instant now
    ) {
        if (!authenticatedNodeId.equals(binding.nodeId())) {
            throw bindingMismatch();
        }
        return new MapSqlParameterSource()
            .addValue("nodeHandle", authenticatedNodeId)
            .addValue("bindingAttemptHandle", binding.attemptHandle())
            .addValue("leaseEpoch", binding.leaseEpoch())
            .addValue("fencingTokenDigest", binding.fencingTokenDigest())
            .addValue("now", now);
    }

    private PublicationRow onePublication(
        String sql,
        MapSqlParameterSource parameters
    ) {
        List<PublicationRow> rows = jdbc.query(
            sql,
            parameters,
            (result, index) -> new PublicationRow(
                result.getLong("session_id"),
                result.getLong("binding_id"),
                result.getLong("job_id"),
                result.getLong("attempt_id"),
                result.getLong("project_id"),
                result.getLong("node_id"),
                new BimWorkerProtocolV1.WorkerBinding(
                    result.getString("node_handle"),
                    result.getString("attempt_handle"),
                    result.getLong("attempt_lease_epoch"),
                    result.getString("fencing_token_digest")
                ),
                result.getString("command_handle"),
                result.getString("batch_handle"),
                result.getString("semantic_candidate_digest"),
                RemoteState.valueOf(result.getString("state")),
                result.getString("publication_handle"),
                nullableLong(result.getObject("artifact_set_id")),
                result.getString("artifact_set_digest"),
                result.getString("safe_reason_code")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException("publication identity is not unique");
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private AuthorizationRow findAuthorization(
        String authorizationHandle,
        boolean lock
    ) {
        return oneAuthorization(
            authorizationSelect()
                + " WHERE authorization.authorization_handle"
                + " = :authorizationHandle"
                + (lock ? " FOR UPDATE" : ""),
            Map.of("authorizationHandle", authorizationHandle)
        );
    }

    private AuthorizationRow findAuthorizationByPublication(
        long publicationSessionId,
        boolean lock
    ) {
        return oneAuthorization(
            authorizationSelect()
                + " WHERE authorization.publication_session_id = :sessionId"
                + (lock ? " FOR UPDATE" : ""),
            Map.of("sessionId", publicationSessionId)
        );
    }

    private static String authorizationSelect() {
        return """
            SELECT authorization.id, authorization.publication_session_id,
                   authorization.binding_id, authorization.job_id,
                   authorization.attempt_id, authorization.project_id,
                   authorization.node_id, authorization.issued_request_id,
                   authorization.authorization_handle,
                   authorization.cleanup_credential_hash,
                   authorization.publication_handle,
                   authorization.batch_handle,
                   authorization.artifact_set_digest,
                   authorization.state, authorization.row_version,
                   authorization.issued_at, authorization.expires_at,
                   LEAST(authorization.issued_at, authorization.created_at)
                       AS first_issued_at,
                   node.node_handle, node.status AS node_status,
                   binding.attempt_handle, binding.attempt_lease_epoch,
                   binding.fencing_token_digest,
                   binding.state AS binding_state,
                   binding.revocation_reason_code AS binding_revocation_reason,
                   binding.lease_expires_at,
                   publication.command_handle,
                   publication.state AS publication_state,
                   publication.artifact_set_id
            FROM visualization_bim_worker_cleanup_authorizations authorization
            JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.id = authorization.binding_id
             AND binding.job_id = authorization.job_id
             AND binding.attempt_id = authorization.attempt_id
             AND binding.project_id = authorization.project_id
             AND binding.node_id = authorization.node_id
            JOIN visualization_bim_worker_nodes node
              ON node.id = authorization.node_id
            JOIN visualization_bim_worker_upload_publications publication
              ON publication.session_id = authorization.publication_session_id
            """;
    }

    private AuthorizationRow oneAuthorization(
        String sql,
        Map<String, ?> parameters
    ) {
        List<AuthorizationRow> rows = jdbc.query(
            sql,
            parameters,
            (result, index) -> new AuthorizationRow(
                result.getLong("id"),
                result.getLong("publication_session_id"),
                result.getLong("binding_id"),
                result.getLong("job_id"),
                result.getLong("attempt_id"),
                result.getLong("project_id"),
                result.getLong("node_id"),
                result.getString("issued_request_id"),
                result.getString("authorization_handle"),
                result.getString("cleanup_credential_hash"),
                result.getString("publication_handle"),
                result.getString("batch_handle"),
                result.getString("artifact_set_digest"),
                result.getString("state"),
                result.getLong("row_version"),
                instant(result.getTimestamp("issued_at")),
                instant(result.getTimestamp("expires_at")),
                instant(result.getTimestamp("first_issued_at")),
                result.getString("node_handle"),
                result.getString("node_status"),
                result.getString("attempt_handle"),
                result.getLong("attempt_lease_epoch"),
                result.getString("fencing_token_digest"),
                result.getString("binding_state"),
                result.getString("binding_revocation_reason"),
                instant(result.getTimestamp("lease_expires_at")),
                result.getString("command_handle"),
                result.getString("publication_state"),
                nullableLong(result.getObject("artifact_set_id"))
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException("cleanup authorization is not unique");
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private AcknowledgementRow findAcknowledgement(String requestId) {
        List<AcknowledgementRow> rows = jdbc.query(
            """
            SELECT authorization_id, request_id, receipt_handle, result,
                   failure_code, failure_summary, cleanup_evidence_digest,
                   completed_at
            FROM visualization_bim_worker_cleanup_acknowledgements
            WHERE request_id = :requestId
            """,
            Map.of("requestId", requestId),
            (result, index) -> new AcknowledgementRow(
                result.getLong("authorization_id"),
                result.getString("request_id"),
                result.getString("receipt_handle"),
                BimWorkerPublicationContracts.CleanupResult.valueOf(
                    result.getString("result")
                ),
                result.getString("failure_code"),
                result.getString("failure_summary"),
                result.getString("cleanup_evidence_digest"),
                instant(result.getTimestamp("completed_at"))
            )
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static String cleanupTokenIdentity(
        PublicationRow row,
        IssueCommand command
    ) {
        BimWorkerProtocolV1.WorkerBinding binding = command.binding();
        return String.join(
            "\n",
            "CLEANUP_AUTHORIZATION_V1",
            command.requestId(),
            Long.toString(row.sessionId()),
            Long.toString(row.bindingId()),
            Long.toString(row.jobId()),
            Long.toString(row.attemptId()),
            Long.toString(row.projectId()),
            Long.toString(row.nodeId()),
            row.publicationHandle(),
            row.batchHandle(),
            row.artifactSetDigest(),
            command.authenticatedNodeId(),
            command.attemptHandle(),
            binding.nodeId(),
            binding.attemptHandle(),
            Long.toString(binding.leaseEpoch()),
            binding.fencingTokenDigest()
        );
    }

    private static void requireSameIssuedAuthorization(
        AuthorizationRow existing,
        PublicationRow publication,
        IssueCommand command,
        String authorizationHandle,
        String cleanupCredential
    ) {
        boolean exact = "ISSUED".equals(existing.state())
            && existing.expiresAt().isAfter(command.issuedAt())
            && sameAuthorizationScope(existing, publication, command)
            && existing.issuedRequestId().equals(command.requestId())
            && existing.authorizationHandle().equals(authorizationHandle)
            && constantTimeCredentialMatch(
                existing.credentialHash(),
                cleanupCredential
            );
        if (!exact) {
            throw failure(
                BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                "cleanup authorization identity does not match"
            );
        }
    }

    private static boolean sameAuthorizationScope(
        AuthorizationRow existing,
        PublicationRow publication,
        IssueCommand command
    ) {
        BimWorkerProtocolV1.WorkerBinding binding = command.binding();
        return existing.publicationSessionId() == publication.sessionId()
            && existing.bindingId() == publication.bindingId()
            && existing.jobId() == publication.jobId()
            && existing.attemptId() == publication.attemptId()
            && existing.projectId() == publication.projectId()
            && existing.nodeId() == publication.nodeId()
            && existing.publicationHandle().equals(
                publication.publicationHandle()
            )
            && existing.batchHandle().equals(publication.batchHandle())
            && existing.artifactSetDigest().equals(
                publication.artifactSetDigest()
            )
            && existing.nodeHandle().equals(command.authenticatedNodeId())
            && existing.nodeHandle().equals(binding.nodeId())
            && existing.attemptHandle().equals(command.attemptHandle())
            && existing.attemptHandle().equals(binding.attemptHandle())
            && existing.leaseEpoch() == binding.leaseEpoch()
            && existing.fencingTokenDigest().equals(
                binding.fencingTokenDigest()
            )
            && isCleanupCapableNodeState(existing.nodeState())
            && "ACTIVE".equals(existing.bindingState())
            && "ACCEPTED".equals(existing.publicationState());
    }

    private static IssuedAuthorization issued(
        PublicationRow row,
        String authorizationHandle,
        String cleanupCredential,
        Instant issuedAt,
        Instant expiresAt
    ) {
        return new IssuedAuthorization(
            authorizationHandle,
            cleanupCredential,
            row.binding(),
            row.publicationHandle(),
            row.batchHandle(),
            row.artifactSetDigest(),
            issuedAt,
            expiresAt
        );
    }

    private void requireAcknowledgementIdentity(
        AcknowledgeCommand command,
        AuthorizationRow row,
        boolean replay
    ) {
        var request = command.request();
        var binding = request.binding();
        boolean exact = command.authenticatedNodeId().equals(row.nodeHandle())
            && command.authenticatedNodeId().equals(binding.nodeId())
            && command.attemptHandle().equals(row.attemptHandle())
            && command.attemptHandle().equals(binding.attemptHandle())
            && binding.leaseEpoch() == row.leaseEpoch()
            && binding.fencingTokenDigest().equals(row.fencingTokenDigest())
            && isCleanupCapableNodeState(row.nodeState())
            && (
                "ACTIVE".equals(row.bindingState())
                    || (
                        replay
                            && "REVOKED".equals(row.bindingState())
                            && "PUBLICATION_CLEANUP_ACKNOWLEDGED".equals(
                                row.bindingRevocationReason()
                            )
                    )
            )
            && request.publicationHandle().equals(row.publicationHandle())
            && request.batchHandle().equals(row.batchHandle())
            && request.artifactSetDigest().equals(row.artifactSetDigest())
            && "ACCEPTED".equals(row.publicationState());
        if (!exact) throw bindingMismatch();
    }

    private boolean isStillCurrentReady(AuthorizationRow row) {
        List<Long> current = jdbc.queryForList(
            """
            SELECT artifact.id
            FROM visualization_bim_worker_upload_publications publication
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = publication.artifact_set_id
             AND artifact.status = 'READY'
             AND artifact.artifact_set_digest = :artifactSetDigest
            JOIN visualization_bim_lw_ready_pointers ready
              ON ready.current_artifact_set_id = artifact.id
             AND ready.project_id = artifact.project_id
             AND ready.model_id = artifact.model_id
             AND ready.file_id = artifact.file_id
             AND ready.revision_id = artifact.revision_id
             AND ready.source_object_version_id = artifact.source_object_version_id
             AND ready.desired_profile = artifact.desired_profile
             AND ready.readiness_level = 'VISUAL'
            JOIN visualization_bim_lw_outbox outbox
              ON outbox.artifact_set_id = artifact.id
             AND outbox.event_type = 'BIM_VISUAL_READY'
            JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.id = :bindingId
             AND binding.state = 'ACTIVE'
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
             AND node.status IN ('ACTIVE', 'PAUSED')
            WHERE publication.session_id = :sessionId
              AND publication.state = 'ACCEPTED'
              AND publication.publication_handle = :publicationHandle
              AND publication.artifact_set_id = :artifactSetId
            FOR UPDATE
            """,
            new MapSqlParameterSource()
                .addValue("artifactSetDigest", row.artifactSetDigest())
                .addValue("bindingId", row.bindingId())
                .addValue("sessionId", row.publicationSessionId())
                .addValue("publicationHandle", row.publicationHandle())
                .addValue("artifactSetId", row.artifactSetId()),
            Long.class
        );
        return current.size() == 1
            && Objects.equals(current.getFirst(), row.artifactSetId());
    }

    private void insertAcknowledgement(
        AuthorizationRow authorization,
        AcknowledgeCommand command
    ) {
        var request = command.request();
        int inserted = jdbc.update(
            """
            INSERT INTO visualization_bim_worker_cleanup_acknowledgements (
                authorization_id, publication_session_id, binding_id,
                job_id, attempt_id, project_id, node_id, request_id,
                receipt_handle, result, failure_code, failure_summary,
                cleanup_evidence_digest, completed_at, received_at, state
            ) VALUES (
                :authorizationId, :sessionId, :bindingId,
                :jobId, :attemptId, :projectId, :nodeId, :requestId,
                :receiptHandle, :result, :failureCode, :failureSummary,
                :evidenceDigest, :completedAt, :receivedAt, 'ACCEPTED'
            )
            """,
            new MapSqlParameterSource()
                .addValue("authorizationId", authorization.id())
                .addValue("sessionId", authorization.publicationSessionId())
                .addValue("bindingId", authorization.bindingId())
                .addValue("jobId", authorization.jobId())
                .addValue("attemptId", authorization.attemptId())
                .addValue("projectId", authorization.projectId())
                .addValue("nodeId", authorization.nodeId())
                .addValue("requestId", request.metadata().requestId())
                .addValue("receiptHandle", command.receiptHandle())
                .addValue("result", request.result().name())
                .addValue("failureCode", request.failureCode())
                .addValue("failureSummary", request.failureSummary())
                .addValue(
                    "evidenceDigest",
                    request.cleanupEvidenceDigest()
                )
                .addValue("completedAt", request.completedAt())
                .addValue("receivedAt", command.receivedAt())
        );
        if (inserted != 1) throw concurrent();
    }

    private void acknowledgeAuthorization(
        AuthorizationRow row,
        Instant acknowledgedAt
    ) {
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_cleanup_authorizations
            SET state = 'ACKNOWLEDGED', acknowledged_at = :acknowledgedAt,
                row_version = row_version + 1
            WHERE id = :id AND row_version = :rowVersion
              AND state = 'ISSUED' AND expires_at > :acknowledgedAt
            """,
            Map.of(
                "acknowledgedAt", acknowledgedAt,
                "id", row.id(),
                "rowVersion", row.rowVersion()
            )
        );
        if (updated != 1) throw concurrent();
    }

    private void closeAttemptBinding(
        AuthorizationRow row,
        Instant acknowledgedAt
    ) {
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_attempt_bindings
            SET state = 'REVOKED',
                revoked_at = COALESCE(revoked_at, :acknowledgedAt),
                revocation_reason_code =
                    'PUBLICATION_CLEANUP_ACKNOWLEDGED',
                row_version = row_version + 1
            WHERE id = :bindingId
              AND state = 'ACTIVE'
            """,
            Map.of(
                "acknowledgedAt", acknowledgedAt,
                "bindingId", row.bindingId()
            )
        );
        if (updated == 1) return;
        Long alreadyClosed = jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM visualization_bim_worker_attempt_bindings
            WHERE id = :bindingId
              AND state = 'REVOKED'
              AND revocation_reason_code =
                  'PUBLICATION_CLEANUP_ACKNOWLEDGED'
            """,
            Map.of("bindingId", row.bindingId()),
            Long.class
        );
        if (!Long.valueOf(1L).equals(alreadyClosed)) throw concurrent();
    }

    private void expireAuthorization(AuthorizationRow row, Instant now) {
        jdbc.update(
            """
            UPDATE visualization_bim_worker_cleanup_authorizations
            SET state = 'EXPIRED', row_version = row_version + 1
            WHERE id = :id AND row_version = :rowVersion
              AND state = 'ISSUED' AND expires_at <= :now
            """,
            Map.of("id", row.id(), "rowVersion", row.rowVersion(), "now", now)
        );
    }

    private static boolean sameAcknowledgement(
        AcknowledgementRow existing,
        AuthorizationRow authorization,
        AcknowledgeCommand command
    ) {
        var request = command.request();
        return existing.authorizationId() == authorization.id()
            && existing.requestId().equals(request.metadata().requestId())
            && existing.result() == request.result()
            && Objects.equals(existing.failureCode(), request.failureCode())
            && Objects.equals(
                existing.failureSummary(),
                request.failureSummary()
            )
            && existing.evidenceDigest().equals(
                request.cleanupEvidenceDigest()
            )
            && sameMysqlTimestamp(
                existing.completedAt(),
                request.completedAt()
            );
    }

    static boolean sameMysqlTimestamp(Instant left, Instant right) {
        return roundToMysqlMicrosecond(left).equals(
            roundToMysqlMicrosecond(right)
        );
    }

    private static Instant roundToMysqlMicrosecond(Instant value) {
        long micros = (value.getNano() + 500L) / 1_000L;
        if (micros == 1_000_000L) {
            return Instant.ofEpochSecond(value.getEpochSecond() + 1L);
        }
        return Instant.ofEpochSecond(
            value.getEpochSecond(),
            micros * 1_000L
        );
    }

    private static boolean constantTimeCredentialMatch(
        String expectedHash,
        String plaintext
    ) {
        return MessageDigest.isEqual(
            HexFormat.of().parseHex(expectedHash),
            HexFormat.of().parseHex(sha256(plaintext))
        );
    }

    private static boolean isCleanupCapableNodeState(String state) {
        return "ACTIVE".equals(state) || "PAUSED".equals(state);
    }

    private static String deterministicPublicationHandle(PublicationRow row) {
        return "bimpublication_" + sha256(
            row.commandHandle()
                + "\n"
                + row.batchHandle()
                + "\n"
                + row.semanticCandidateDigest()
                + "\n"
        );
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static BimWorkerPublicationCleanupException bindingMismatch() {
        return failure(
            BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
            "worker publication binding does not match"
        );
    }

    private static BimWorkerPublicationCleanupException concurrent() {
        return failure(
            BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
            "cleanup state changed concurrently"
        );
    }

    private static BimWorkerPublicationCleanupException failure(
        BimWorkerErrorCode code,
        String message
    ) {
        return new BimWorkerPublicationCleanupException(code, message);
    }

    private record PublicationRow(
        long sessionId,
        long bindingId,
        long jobId,
        long attemptId,
        long projectId,
        long nodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        RemoteState state,
        String publicationHandle,
        Long artifactSetId,
        String artifactSetDigest,
        String safeReasonCode
    ) { }

    private record AuthorizationRow(
        long id,
        long publicationSessionId,
        long bindingId,
        long jobId,
        long attemptId,
        long projectId,
        long nodeId,
        String issuedRequestId,
        String authorizationHandle,
        String credentialHash,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        String state,
        long rowVersion,
        Instant issuedAt,
        Instant expiresAt,
        Instant firstIssuedAt,
        String nodeHandle,
        String nodeState,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        String bindingState,
        String bindingRevocationReason,
        Instant bindingExpiresAt,
        String commandHandle,
        String publicationState,
        Long artifactSetId
    ) { }

    private record AcknowledgementRow(
        long authorizationId,
        String requestId,
        String receiptHandle,
        BimWorkerPublicationContracts.CleanupResult result,
        String failureCode,
        String failureSummary,
        String evidenceDigest,
        Instant completedAt
    ) { }
}
