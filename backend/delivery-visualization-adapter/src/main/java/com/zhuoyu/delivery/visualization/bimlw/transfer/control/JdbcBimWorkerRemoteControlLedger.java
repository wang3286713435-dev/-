package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerPublicationCleanupStoreAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupStorePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V92-backed control ledger for one mTLS-authenticated remote BIM worker.
 *
 * <p>This class deliberately delegates exact source authorization to
 * {@link BimWorkerAttemptAccessPort}. It never repeats the objectification
 * joins or exposes physical storage coordinates.</p>
 */
public final class JdbcBimWorkerRemoteControlLedger
    implements BimWorkerRemoteControlLedgerPort {

    private static final Logger RECOVERY_LOG = LoggerFactory.getLogger(
        JdbcBimWorkerRemoteControlLedger.class.getName()
    );
    private static final long MIN_FREE_MEMORY_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long MIN_FREE_WORK_DISK_BYTES = 10L * 1024 * 1024 * 1024;
    private static final Duration TERMINAL_CLEANUP_TTL = Duration.ofMinutes(10);

    private final ControlStore store;
    private final BimLwV2AttemptClaimPort claims;
    private final BimLwV2AttemptLifecyclePort lifecycle;
    private final BimWorkerAttemptAccessPort access;
    private final BimWorkerRemoteControlPolicy policy;
    private final Clock clock;
    private final BimWorkerOpaqueTokenDeriver tokens;
    private final BimWorkerPublicationCleanupStorePort publicationCleanup;

    public JdbcBimWorkerRemoteControlLedger(
        NamedParameterJdbcTemplate jdbc,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerRemoteControlPolicy policy,
        Clock clock,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        this(
            new JdbcControlStore(jdbc),
            claims,
            lifecycle,
            access,
            policy,
            clock,
            tokens,
            publicationCleanupStore(jdbc, tokens)
        );
    }

    public JdbcBimWorkerRemoteControlLedger(
        NamedParameterJdbcTemplate jdbc,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerRemoteControlPolicy policy,
        Clock clock,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationDecisionStorePort decisions
    ) {
        this(
            new JdbcControlStore(jdbc),
            claims,
            lifecycle,
            access,
            policy,
            clock,
            tokens,
            publicationCleanupStore(jdbc, tokens, decisions)
        );
    }

    JdbcBimWorkerRemoteControlLedger(
        ControlStore store,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerRemoteControlPolicy policy,
        Clock clock,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        this(
            store,
            claims,
            lifecycle,
            access,
            policy,
            clock,
            tokens,
            UnavailablePublicationCleanupStore.INSTANCE
        );
    }

    JdbcBimWorkerRemoteControlLedger(
        ControlStore store,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerRemoteControlPolicy policy,
        Clock clock,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationCleanupStorePort publicationCleanup
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.access = Objects.requireNonNull(access, "access");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.publicationCleanup = Objects.requireNonNull(
            publicationCleanup,
            "publicationCleanup"
        );
    }

    private static BimWorkerPublicationCleanupStorePort
        publicationCleanupStore(
            NamedParameterJdbcTemplate jdbc,
            BimWorkerOpaqueTokenDeriver tokens
        ) {
        javax.sql.DataSource dataSource = Objects.requireNonNull(
            jdbc.getJdbcTemplate().getDataSource(),
            "jdbc data source"
        );
        return new JdbcBimWorkerPublicationCleanupStoreAdapter(
            jdbc,
            new DataSourceTransactionManager(dataSource),
            tokens
        );
    }

    private static BimWorkerPublicationCleanupStorePort
        publicationCleanupStore(
            NamedParameterJdbcTemplate jdbc,
            BimWorkerOpaqueTokenDeriver tokens,
            BimWorkerPublicationDecisionStorePort decisions
        ) {
        javax.sql.DataSource dataSource = Objects.requireNonNull(
            jdbc.getJdbcTemplate().getDataSource(),
            "jdbc data source"
        );
        return new JdbcBimWorkerPublicationCleanupStoreAdapter(
            jdbc,
            new DataSourceTransactionManager(dataSource),
            tokens,
            decisions
        );
    }

    @Override
    public RegistrationResult register(
        BimWorkerControlContracts.NodeRegistrationRequest request
    ) {
        BimWorkerControlContracts.NodeRegistrationRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> registerInTransaction(safe));
    }

    private RegistrationResult registerInTransaction(
        BimWorkerControlContracts.NodeRegistrationRequest request
    ) {
        BimWorkerNodeContracts.CapabilityReport report = request.report();
        NodeRecord node = requireNode(report.nodeId());
        RequestReservation replay = reserveRequest(
            node,
            request.metadata(),
            ControlOperation.NODE_REGISTER,
            BimWorkerRemoteControlRequestDigest.registration(request),
            false
        );
        BimWorkerControlContracts.RegistrationDecision decision;
        if (!List.of("ACTIVE", "PAUSED").contains(node.status())) {
            decision = BimWorkerControlContracts.RegistrationDecision.REJECTED;
        } else if (!"WINDOWS_ONE_STOP".equals(node.nodeKind())) {
            decision = BimWorkerControlContracts.RegistrationDecision.REJECTED;
        } else if (!policy.expectedAgentBuildDigest().equals(
            report.agentBuildDigest()
        )) {
            decision = BimWorkerControlContracts.RegistrationDecision.UPGRADE_AGENT;
        } else if (!report.capabilities().contains(
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
        )) {
            decision = BimWorkerControlContracts.RegistrationDecision.REJECTED;
        } else {
            decision = BimWorkerControlContracts.RegistrationDecision.ACCEPTED;
        }
        store.recordRegistration(node, report, decision, clock.instant());
        store.completeRequest(replay.replayId(), "CONSUMED", null);
        return new RegistrationResult(decision);
    }

    @Override
    public HeartbeatResult heartbeat(
        BimWorkerControlContracts.NodeHeartbeatRequest request
    ) {
        BimWorkerControlContracts.NodeHeartbeatRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> heartbeatInTransaction(safe));
    }

    private HeartbeatResult heartbeatInTransaction(
        BimWorkerControlContracts.NodeHeartbeatRequest safe
    ) {
        NodeRecord node = requireHeartbeatNode(safe.nodeId());
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.NODE_HEARTBEAT,
            BimWorkerRemoteControlRequestDigest.nodeHeartbeat(safe),
            false
        );
        if (!"ACTIVE".equals(node.status())) {
            store.completeRequest(replay.replayId(), "CONSUMED", null);
            return new HeartbeatResult(
                BimWorkerControlContracts.HeartbeatDirective.DRAIN
            );
        }
        Instant receivedAt = clock.instant();
        store.recordHeartbeat(node, safe, receivedAt);
        for (BimWorkerControlContracts.ActiveAttemptHeartbeat attempt
            : safe.attempts()) {
            progressCommand(attempt, receivedAt).ifPresent(
                store::recordAttemptProgress
            );
        }
        boolean resourcesLow = safe.resources().freeMemoryBytes()
            < MIN_FREE_MEMORY_BYTES
            || safe.resources().freeWorkDiskBytes()
                < MIN_FREE_WORK_DISK_BYTES;
        BimWorkerControlContracts.HeartbeatDirective directive =
            safe.state() == BimWorkerControlContracts.NodeRuntimeState.DRAINING
                || resourcesLow
                ? BimWorkerControlContracts.HeartbeatDirective.DRAIN
                : BimWorkerControlContracts.HeartbeatDirective.CONTINUE;
        store.completeRequest(replay.replayId(), "CONSUMED", null);
        return new HeartbeatResult(directive);
    }

    @Override
    public DrainResult drain(
        BimWorkerControlContracts.NodeDrainRequest request
    ) {
        BimWorkerControlContracts.NodeDrainRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> drainInTransaction(safe));
    }

    private DrainResult drainInTransaction(
        BimWorkerControlContracts.NodeDrainRequest safe
    ) {
        NodeRecord node;
        try {
            node = store.requireNodeForClaim(safe.nodeId());
        } catch (IllegalStateException missing) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_NOT_REGISTERED,
                "worker node is not registered"
            );
        }
        if (!"WINDOWS_ONE_STOP".equals(node.nodeKind())
            || "REVOKED".equals(node.status())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_CAPABILITY_MISMATCH,
                "worker node cannot enter remote drain mode"
            );
        }
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.NODE_DRAIN,
            BimWorkerRemoteControlRequestDigest.nodeDrain(safe),
            true
        );
        if (replay.replayed()) {
            if (!"DRAINED".equals(replay.outcome())) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.REQUEST_REPLAYED,
                    "worker drain request is not safely recoverable"
                );
            }
            return new DrainResult(true);
        }
        boolean accepted = store.drainNode(
            node,
            safe,
            replay.replayId(),
            clock.instant()
        );
        store.completeRequest(
            replay.replayId(),
            accepted ? "DRAINED" : "CONSUMED",
            null
        );
        return new DrainResult(accepted);
    }

    @Override
    public Optional<ClaimedWork> claim(
        BimWorkerControlContracts.AttemptClaimRequest request
    ) {
        return Optional.ofNullable(claimResult(request).work());
    }

    @Override
    public ClaimResult claimResult(
        BimWorkerControlContracts.AttemptClaimRequest request
    ) {
        return claimWithAuthenticatedNode(request, null);
    }

    @Override
    public ClaimResult claimResult(
        BimWorkerControlContracts.AttemptClaimRequest request,
        String authenticatedNodeHandle
    ) {
        if (authenticatedNodeHandle == null
            || !authenticatedNodeHandle.equals(request.nodeId())) {
            throw new SecurityException("authenticated worker node does not match");
        }
        return claimWithAuthenticatedNode(request, authenticatedNodeHandle);
    }

    private ClaimResult claimWithAuthenticatedNode(
        BimWorkerControlContracts.AttemptClaimRequest request,
        String authenticatedNodeHandle
    ) {
        BimWorkerControlContracts.AttemptClaimRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> claimInTransaction(safe, authenticatedNodeHandle));
    }

    private ClaimResult claimInTransaction(
        BimWorkerControlContracts.AttemptClaimRequest safe,
        String authenticatedNodeHandle
    ) {
        if (authenticatedNodeHandle != null) access.lockTemporaryClaimScope(authenticatedNodeHandle);
        NodeRecord node = requireWindowsNodeForClaim(safe.nodeId());
        String requestDigest = BimWorkerRemoteControlRequestDigest.claim(safe);
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_CLAIM,
            requestDigest,
            true
        );
        if (replay.replayed()) {
            return replayClaim(node, safe, requestDigest, replay, authenticatedNodeHandle);
        }
        if ("PAUSED".equals(node.status())) {
            store.completeRequest(replay.replayId(), "DRAINED", null);
            return ClaimResult.drained();
        }
        requireClaimCapability(safe, node);
        if (!store.hasClaimCapacity(node, clock.instant())) {
            store.completeRequest(replay.replayId(), "NO_WORK", null);
            return ClaimResult.noWork();
        }
        List<BimLwV2AttemptClaimPort.ClaimedAttempt> claimed =
            claims.claimPending(new BimLwV2AttemptClaimPort.ClaimRequest(
                1,
                BimWorkerRemoteControlPolicy.PROVIDER_ID,
                policy.workerBuildId(),
                policy.converterVersion(),
                policy.providerVersion(),
                policy.configDigest(),
                leaseOwnerPrefix(node.nodeHandle()),
                policy.leaseSeconds(),
                authenticatedNodeHandle
            ));
        if (claimed.isEmpty()) {
            store.completeRequest(replay.replayId(), "NO_WORK", null);
            return ClaimResult.noWork();
        }
        if (claimed.size() != 1) {
            throw new IllegalStateException(
                "remote claim returned more than one attempt"
            );
        }
        BimLwV2AttemptClaimPort.ClaimedAttempt remoteClaim = claimed.getFirst();
        if (remoteClaim.joinedCallerTransaction()
            && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Joined temporary claim requires its metadata caller transaction");
        }
        String identity = claimTokenIdentity(node, safe, requestDigest);
        String attemptHandle = tokens.derive(
            "bimattempt_",
            "CONTROL_CLAIM_ATTEMPT",
            identity
        );
        String credential = tokens.derive(
            "bimcred_",
            "CONTROL_CLAIM_CREDENTIAL",
            identity
        );
        String fenceDigest = sha256(remoteClaim.claim().fencingToken());
        BindingCommand command = new BindingCommand(
            remoteClaim.claim().jobId(),
            remoteClaim.claim().attemptId(),
            node.nodePk(),
            node.nodeHandle(),
            attemptHandle,
            sha256(credential),
            fenceDigest,
            remoteClaim.claim().leaseEpoch(),
            remoteClaim.leaseOwner()
        );
        BoundRecord bound;
        try {
            bound = store.bind(command);
        } catch (RuntimeException failure) {
            if (!remoteClaim.joinedCallerTransaction()) compensateFailedBinding(remoteClaim);
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
                "worker attempt could not be bound safely"
            );
        }
        BimWorkerProtocolV1.WorkerBinding binding = new BimWorkerProtocolV1
            .WorkerBinding(
                node.nodeHandle(),
                attemptHandle,
                remoteClaim.claim().leaseEpoch(),
                fenceDigest
            );
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized;
        try {
            authorized = authorize(node.nodeHandle(), binding, credential);
            requireAuthenticatedClaimContext(authorized, authenticatedNodeHandle);
        } catch (RuntimeException failure) {
            if (remoteClaim.joinedCallerTransaction()) throw failure;
            store.closeBinding(binding, "REVOKED", "BINDING_AUTHORIZATION_FAILED");
            compensateFailedBinding(remoteClaim);
            throw failure;
        }
        store.completeRequest(
            replay.replayId(),
            "CLAIMED",
            bound.bindingId()
        );
        return ClaimResult.claimed(claimedWork(
            claimedAttempt(
                credential,
                binding,
                authorized.source(),
                bound.leaseIssuedAt(),
                authorized.leaseExpiresAt(),
                authorized.jobId()
            ),
            bound.attemptNumber()
        ));
    }

    @Override
    public LeaseResult renewLease(
        BimWorkerControlContracts.AttemptLeaseRenewRequest request
    ) {
        BimWorkerControlContracts.AttemptLeaseRenewRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> renewLeaseInTransaction(safe));
    }

    private LeaseResult renewLeaseInTransaction(
        BimWorkerControlContracts.AttemptLeaseRenewRequest safe
    ) {
        access.lockTemporaryWriteScope(safe.binding().nodeId(), safe.binding().attemptHandle());
        NodeRecord node = requireNode(safe.binding().nodeId());
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_HEARTBEAT,
            BimWorkerRemoteControlRequestDigest.leaseRenew(safe),
            false
        );
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            safe.binding().nodeId(),
            safe.binding(),
            safe.attemptCredential()
        );
        lifecycle.renewLease(
            claimOf(authorized),
            authorized.leaseOwner(),
            policy.leaseSeconds()
        );
        Instant expiresAt = store.synchronizeLease(
            authorized,
            policy.leaseSeconds()
        );
        progressCommand(safe, clock.instant()).ifPresent(
            store::recordAttemptProgress
        );
        store.completeRequest(replay.replayId(), "CONSUMED", null);
        return new LeaseResult(
            BimWorkerControlContracts.LeaseDirective.CONTINUE,
            safe.binding(),
            expiresAt,
            null
        );
    }

    @Override
    public FinalResult finalStatus(
        BimWorkerControlContracts.AttemptFinalReport report
    ) {
        BimWorkerControlContracts.AttemptFinalReport safe =
            Objects.requireNonNull(report, "report");
        return store.inTransaction(() -> finalStatusInTransaction(safe));
    }

    private FinalResult finalStatusInTransaction(
        BimWorkerControlContracts.AttemptFinalReport safe
    ) {
        access.lockTemporaryWriteScope(safe.binding().nodeId(), safe.binding().attemptHandle());
        NodeRecord node = requireNode(safe.binding().nodeId());
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_FINAL_STATUS,
            BimWorkerRemoteControlRequestDigest.finalStatus(safe),
            false
        );
        if (safe.status()
            == BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED
            || safe.status()
                == BimWorkerControlContracts.ServerAttemptStatus.CANCELED
            || safe.status()
                == BimWorkerControlContracts.ServerAttemptStatus.SUPERSEDED) {
            BimWorkerControlContracts.ServerAttemptStatus actual =
                store.authorizeTerminal(safe);
            store.completeRequest(replay.replayId(), "CONSUMED", null);
            return new FinalResult(actual, actual == safe.status());
        }
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            safe.binding().nodeId(),
            safe.binding(),
            safe.attemptCredential()
        );
        switch (safe.status()) {
            case RETRYABLE_FAILED -> lifecycle.failOwnedAttempt(
                claimOf(authorized),
                authorized.leaseOwner(),
                BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE,
                safe.failureCode(),
                safe.failureSummary()
            );
            case FINAL_FAILED -> lifecycle.failOwnedAttempt(
                claimOf(authorized),
                authorized.leaseOwner(),
                BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
                safe.failureCode(),
                safe.failureSummary()
            );
            case OUTCOME_UNKNOWN -> lifecycle.markRemoteOutcomeUnknown(
                claimOf(authorized)
            );
            case SUCCEEDED, CANCELED, SUPERSEDED -> throw new AssertionError(
                "terminal acknowledgement is handled before active access"
            );
            default -> throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID,
                "worker final status is not accepted by this endpoint"
            );
        }
        store.closeBinding(
            safe.binding(),
            safe.status() == BimWorkerControlContracts.ServerAttemptStatus
                .OUTCOME_UNKNOWN ? "EXPIRED" : "REVOKED",
            safe.status().name()
        );
        store.completeRequest(replay.replayId(), "CONSUMED", null);
        return new FinalResult(safe.status(), true);
    }

    @Override
    public CancelAckResult acknowledgeCancellation(
        BimWorkerControlContracts.AttemptCancelAcknowledgement request
    ) {
        BimWorkerControlContracts.AttemptCancelAcknowledgement safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> acknowledgeCancellationInTransaction(
            safe
        ));
    }

    private CancelAckResult acknowledgeCancellationInTransaction(
        BimWorkerControlContracts.AttemptCancelAcknowledgement safe
    ) {
        NodeRecord node = requireNode(safe.binding().nodeId());
        String digest = BimWorkerRemoteControlRequestDigest
            .cancelAcknowledgement(safe);
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_CANCEL_ACK,
            digest,
            true
        );
        String receiptHandle = tokens.derive(
            "bimcancelack_",
            "CONTROL_CANCEL_ACK_RECEIPT",
            node.nodeHandle()
                + ":"
                + safe.metadata().requestId()
                + ":"
                + digest
                + ":"
                + safe.binding().attemptHandle()
        );
        CancelAckCommand command = new CancelAckCommand(
            replay.replayId(),
            safe.metadata().requestId(),
            safe.binding(),
            sha256(safe.attemptCredential()),
            receiptHandle,
            safe.reason(),
            safe.interruptedPhase(),
            safe.acknowledgedAt(),
            clock.instant()
        );
        CancelAckRecord acknowledged;
        if (replay.replayed()) {
            if (!"CANCEL_ACKED".equals(replay.outcome())
                || replay.responseBindingId() == null) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.REQUEST_REPLAYED,
                    "worker cancellation acknowledgement is not recoverable"
                );
            }
            acknowledged = store.loadCancellationAcknowledgement(
                replay.responseBindingId(),
                command
            ).orElseThrow(() -> new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "worker cancellation acknowledgement binding is invalid"
            ));
        } else {
            acknowledged = store.acknowledgeCancellation(command);
            store.completeRequest(
                replay.replayId(),
                "CANCEL_ACKED",
                acknowledged.bindingId()
            );
        }
        return new CancelAckResult(
            acknowledged.binding(),
            acknowledged.receiptHandle(),
            acknowledged.status(),
            true
        );
    }

    @Override
    public TerminalCleanupAuthorizationResult authorizeTerminalCleanup(
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            request
    ) {
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            safe = Objects.requireNonNull(request, "request");
        return store.inTransaction(() ->
            authorizeTerminalCleanupInTransaction(safe)
        );
    }

    private TerminalCleanupAuthorizationResult
        authorizeTerminalCleanupInTransaction(
            BimWorkerControlContracts
                .AttemptTerminalCleanupAuthorizationRequest safe
        ) {
        NodeRecord node = requireNode(safe.binding().nodeId());
        String digest = BimWorkerRemoteControlRequestDigest
            .terminalCleanupAuthorization(safe);
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE,
            digest,
            true
        );
        String identity = node.nodeHandle() + ":"
            + safe.metadata().requestId() + ":" + digest + ":"
            + safe.binding().attemptHandle();
        String authorizationHandle = tokens.derive(
            "bimattemptcleanupauth_",
            "CONTROL_TERMINAL_CLEANUP_AUTHORIZATION",
            identity
        );
        String cleanupCredential = tokens.derive(
            "bimattemptcleanup_",
            "CONTROL_TERMINAL_CLEANUP_CREDENTIAL",
            identity
        );
        Instant issuedAt = clock.instant();
        TerminalCleanupAuthorizationCommand command =
            new TerminalCleanupAuthorizationCommand(
                replay.replayId(),
                safe.metadata().requestId(),
                safe.binding(),
                sha256(safe.attemptCredential()),
                authorizationHandle,
                sha256(cleanupCredential),
                issuedAt,
                issuedAt.plus(TERMINAL_CLEANUP_TTL)
            );
        TerminalCleanupAuthorizationRecord authorized;
        if (replay.replayed()) {
            if (!"CLEANUP_ALLOWED".equals(replay.outcome())
                || replay.responseBindingId() == null) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.REQUEST_REPLAYED,
                    "terminal cleanup authorization is not recoverable"
                );
            }
            authorized = store.loadTerminalCleanupAuthorization(
                replay.responseBindingId(),
                command
            ).orElseThrow(() -> new BimWorkerRemoteControlException(
                BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                "terminal cleanup authorization binding is invalid"
            ));
        } else {
            authorized = store.authorizeTerminalCleanup(command);
            store.completeRequest(
                replay.replayId(),
                "CLEANUP_ALLOWED",
                authorized.bindingId()
            );
        }
        return new TerminalCleanupAuthorizationResult(
            authorized.binding(),
            authorized.authorizationHandle(),
            cleanupCredential,
            authorized.terminalStatus(),
            authorized.issuedAt(),
            authorized.expiresAt()
        );
    }

    @Override
    public TerminalCleanupAckResult acknowledgeTerminalCleanup(
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement request
    ) {
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() ->
            acknowledgeTerminalCleanupInTransaction(safe)
        );
    }

    private TerminalCleanupAckResult acknowledgeTerminalCleanupInTransaction(
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement safe
    ) {
        NodeRecord node = requireNode(safe.binding().nodeId());
        String digest = BimWorkerRemoteControlRequestDigest
            .terminalCleanupAcknowledgement(safe);
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_TERMINAL_CLEANUP_ACK,
            digest,
            true
        );
        String receiptHandle = tokens.derive(
            "bimattemptcleanupack_",
            "CONTROL_TERMINAL_CLEANUP_ACK_RECEIPT",
            node.nodeHandle() + ":" + safe.metadata().requestId() + ":"
                + digest + ":" + safe.authorizationHandle()
        );
        TerminalCleanupAckCommand command = new TerminalCleanupAckCommand(
            replay.replayId(),
            safe.metadata().requestId(),
            safe.binding(),
            safe.authorizationHandle(),
            sha256(safe.cleanupCredential()),
            receiptHandle,
            safe.result(),
            safe.failureCode(),
            safe.failureSummary(),
            safe.evidenceDigest(),
            safe.completedAt(),
            clock.instant()
        );
        TerminalCleanupAckRecord acknowledged;
        if (replay.replayed()) {
            if (!"CLEANUP_ACKED".equals(replay.outcome())
                || replay.responseBindingId() == null) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.CLEANUP_ACK_REPLAYED,
                    "terminal cleanup acknowledgement is not recoverable"
                );
            }
            acknowledged = store.loadTerminalCleanupAcknowledgement(
                replay.responseBindingId(),
                command
            ).orElseThrow(() -> new BimWorkerRemoteControlException(
                BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                "terminal cleanup acknowledgement binding is invalid"
            ));
        } else {
            acknowledged = store.acknowledgeTerminalCleanup(command);
            store.completeRequest(
                replay.replayId(),
                "CLEANUP_ACKED",
                acknowledged.bindingId()
            );
        }
        return new TerminalCleanupAckResult(
            acknowledged.binding(),
            acknowledged.authorizationHandle(),
            acknowledged.receiptHandle(),
            acknowledged.result(),
            true
        );
    }

    @Override
    public List<BimWorkerControlContracts.RecoveryDecision> recover(
        BimWorkerControlContracts.AttemptRecoveryRequest request
    ) {
        BimWorkerControlContracts.AttemptRecoveryRequest safe =
            Objects.requireNonNull(request, "request");
        return store.inTransaction(() -> recoverInTransaction(safe));
    }

    private List<BimWorkerControlContracts.RecoveryDecision>
        recoverInTransaction(
            BimWorkerControlContracts.AttemptRecoveryRequest safe
        ) {
        for (var candidate : safe.candidates()) access.lockTemporaryWriteScope(safe.nodeId(), candidate.binding().attemptHandle());
        NodeRecord node = requireRecoverableWindowsNode(safe.nodeId());
        String requestDigest = BimWorkerRemoteControlRequestDigest.recovery(
            safe
        );
        RequestReservation replay = reserveRequest(
            node,
            safe.metadata(),
            ControlOperation.ATTEMPT_RECOVERY,
            requestDigest,
            true
        );
        List<BimWorkerControlContracts.RecoveryDecision> decisions =
            new ArrayList<>(safe.candidates().size());
        for (BimWorkerControlContracts.RecoveryCandidate candidate
            : safe.candidates()) {
            decisions.add(recoverOne(
                safe.nodeId(),
                safe.metadata().requestId(),
                safe.metadata().sentAt(),
                requestDigest,
                candidate
            ));
        }
        if (!replay.replayed()) {
            store.completeRequest(replay.replayId(), "RECOVERED", null);
        }
        return List.copyOf(decisions);
    }

    private BimWorkerControlContracts.RecoveryDecision recoverOne(
        String nodeId,
        String requestId,
        Instant sentAt,
        String requestDigest,
        BimWorkerControlContracts.RecoveryCandidate candidate
    ) {
        String credential = tokens.derive(
            "bimcred_",
            "CONTROL_RECOVERY_CREDENTIAL",
            nodeId
                + ":"
                + requestId
                + ":"
                + requestDigest
                + ":"
                + candidate.binding().attemptHandle()
        );
        Instant receivedAt = clock.instant();
        Instant recoveryLeaseExpiresAt = receivedAt
            .plusSeconds(policy.leaseSeconds())
            .truncatedTo(ChronoUnit.SECONDS);
        Optional<RecoveryRecord> recovered = store.rotateRecoveryCredential(
            nodeId,
            candidate,
            sha256(credential),
            receivedAt,
            receivedAt.minus(policy.replayRetention()),
            recoveryLeaseExpiresAt
        );
        if (recovered.isEmpty()) {
            RECOVERY_LOG.warn(
                "Remote BIM worker recovery stopped safely before credential rotation "
                    + "(attemptSuffix={}, localPhase={}, leaseEpoch={}, fenceSuffix={}).",
                candidate.binding().attemptHandle().substring(
                    candidate.binding().attemptHandle().length() - 12
                ),
                candidate.localPhase(),
                candidate.binding().leaseEpoch(),
                candidate.binding().fencingTokenDigest().substring(52)
            );
            return recoveryStop(candidate.binding().attemptHandle());
        }
        RecoveryRecord record = recovered.orElseThrow();
        if (record.terminalStatus() != null) {
            if (record.terminalStatus()
                == BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED) {
                BimWorkerControlContracts.RecoveryCleanupAuthorization
                    cleanup = issueRecoveryPublishedCleanupAuthorization(
                        nodeId,
                        requestId,
                        requestDigest,
                        candidate.binding()
                    );
                return new BimWorkerControlContracts.RecoveryDecision(
                    candidate.binding().attemptHandle(),
                    BimWorkerControlContracts.RecoveryAction
                        .REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    cleanup
                );
            }
            if (isTerminalAttemptCleanupStatus(record.terminalStatus())) {
                BimWorkerControlContracts.RecoveryCleanupAuthorization
                    cleanup =
                    issueRecoveryTerminalCleanupAuthorization(
                        nodeId,
                        requestId,
                        sentAt,
                        requestDigest,
                        candidate.binding(),
                        credential
                    );
                return new BimWorkerControlContracts.RecoveryDecision(
                    candidate.binding().attemptHandle(),
                    BimWorkerControlContracts.RecoveryAction
                        .STOP_AND_QUARANTINE,
                    null,
                    null,
                    cleanup
                );
            }
            return new BimWorkerControlContracts.RecoveryDecision(
                candidate.binding().attemptHandle(),
                BimWorkerControlContracts.RecoveryAction.STOP_AND_QUARANTINE,
                null,
                null
            );
        }
        try {
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
                nodeId,
                candidate.binding(),
                credential
            );
            BimWorkerAttemptContracts.ClaimedAttempt refreshed = claimedAttempt(
                credential,
                candidate.binding(),
                authorized.source(),
                record.leaseIssuedAt(),
                authorized.leaseExpiresAt(),
                authorized.jobId()
            );
            ClaimedWork resumed = claimedWork(
                refreshed,
                record.attemptNumber()
            );
            return new BimWorkerControlContracts.RecoveryDecision(
                candidate.binding().attemptHandle(),
                BimWorkerControlContracts.RecoveryAction.RESUME,
                resumed.attempt(),
                resumed.execution()
            );
        } catch (RuntimeException denied) {
            RECOVERY_LOG.warn(
                "Remote BIM worker recovery stopped safely after {}.",
                denied.getClass().getSimpleName()
            );
            return recoveryStop(candidate.binding().attemptHandle());
        }
    }

    private BimWorkerControlContracts.RecoveryCleanupAuthorization
        issueRecoveryPublishedCleanupAuthorization(
            String nodeId,
            String recoveryRequestId,
            String recoveryRequestDigest,
            BimWorkerProtocolV1.WorkerBinding binding
        ) {
        String requestId = tokens.derive(
            "bimrequest_",
            "CONTROL_RECOVERY_PUBLICATION_CLEANUP_REQUEST",
            nodeId + ":" + recoveryRequestId + ":"
                + recoveryRequestDigest + ":" + binding.attemptHandle()
        );
        Instant issuedAt = clock.instant();
        BimWorkerPublicationCleanupStorePort.IssuedAuthorization issued =
            publicationCleanup.issue(
                new BimWorkerPublicationCleanupStorePort.IssueCommand(
                    binding.attemptHandle(),
                    nodeId,
                    binding,
                    requestId,
                    issuedAt,
                    issuedAt.plus(TERMINAL_CLEANUP_TTL)
                )
            );
        return new BimWorkerControlContracts.RecoveryCleanupAuthorization(
            issued.binding(),
            issued.authorizationHandle(),
            issued.cleanupCredential(),
            BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED,
            issued.publicationHandle(),
            issued.batchHandle(),
            issued.artifactSetDigest(),
            issued.issuedAt(),
            issued.expiresAt()
        );
    }

    private BimWorkerControlContracts.RecoveryCleanupAuthorization
        issueRecoveryTerminalCleanupAuthorization(
            String nodeId,
            String recoveryRequestId,
            Instant sentAt,
            String recoveryRequestDigest,
            BimWorkerProtocolV1.WorkerBinding binding,
            String recoveryCredential
        ) {
        String requestId = tokens.derive(
            "bimrequest_",
            "CONTROL_RECOVERY_TERMINAL_CLEANUP_REQUEST",
            nodeId + ":" + recoveryRequestId + ":"
                + recoveryRequestDigest + ":" + binding.attemptHandle()
        );
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            request = new BimWorkerControlContracts
                .AttemptTerminalCleanupAuthorizationRequest(
                    new BimWorkerProtocolV1.Metadata(
                        BimWorkerProtocolV1.VERSION,
                        requestId,
                        sentAt
                    ),
                    binding,
                    recoveryCredential
                );
        TerminalCleanupAuthorizationResult issued =
            authorizeTerminalCleanupInTransaction(request);
        return new BimWorkerControlContracts.RecoveryCleanupAuthorization(
            issued.binding(),
            issued.authorizationHandle(),
            issued.cleanupCredential(),
            issued.terminalStatus(),
            null,
            null,
            null,
            issued.issuedAt(),
            issued.expiresAt()
        );
    }

    private static boolean isTerminalAttemptCleanupStatus(
        BimWorkerControlContracts.ServerAttemptStatus status
    ) {
        return status
            == BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED
            || status
                == BimWorkerControlContracts.ServerAttemptStatus.FINAL_FAILED
            || status == BimWorkerControlContracts.ServerAttemptStatus.CANCELED;
    }

    private static BimWorkerControlContracts.RecoveryDecision recoveryStop(
        String attemptHandle
    ) {
        return new BimWorkerControlContracts.RecoveryDecision(
            attemptHandle,
            BimWorkerControlContracts.RecoveryAction.STOP_AND_QUARANTINE,
            null,
            null
        );
    }

    private ClaimResult replayClaim(
        NodeRecord node,
        BimWorkerControlContracts.AttemptClaimRequest request,
        String requestDigest,
        RequestReservation replay,
        String authenticatedNodeHandle
    ) {
        if ("NO_WORK".equals(replay.outcome())) return ClaimResult.noWork();
        if ("DRAINED".equals(replay.outcome())) return ClaimResult.drained();
        if (!"CLAIMED".equals(replay.outcome())
            || replay.responseBindingId() == null) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
                "worker claim replay is not safely recoverable"
            );
        }
        ClaimReplayRecord recorded = store.loadClaimReplay(
            replay.responseBindingId(),
            node,
            request.metadata().requestId(),
            requestDigest
        ).orElseThrow(() -> new BimWorkerRemoteControlException(
            BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
            "worker claim replay is not safely recoverable"
        ));
        String identity = claimTokenIdentity(node, request, requestDigest);
        String attemptHandle = tokens.derive(
            "bimattempt_",
            "CONTROL_CLAIM_ATTEMPT",
            identity
        );
        String credential = tokens.derive(
            "bimcred_",
            "CONTROL_CLAIM_CREDENTIAL",
            identity
        );
        if (!attemptHandle.equals(recorded.attemptHandle())
            || !sha256(credential).equals(recorded.credentialHash())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "worker claim replay binding is no longer valid"
            );
        }
        BimWorkerProtocolV1.WorkerBinding binding = new BimWorkerProtocolV1
            .WorkerBinding(
                node.nodeHandle(),
                recorded.attemptHandle(),
                recorded.leaseEpoch(),
                recorded.fenceDigest()
            );
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            node.nodeHandle(),
            binding,
            credential
        );
        requireAuthenticatedClaimContext(authorized, authenticatedNodeHandle);
        return ClaimResult.claimed(claimedWork(
            claimedAttempt(
                credential,
                binding,
                authorized.source(),
                recorded.leaseIssuedAt(),
                authorized.leaseExpiresAt(),
                authorized.jobId()
            ),
            recorded.attemptNumber()
        ));
    }

    private void requireAuthenticatedClaimContext(BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
        String authenticatedNodeHandle) {
        if (access.requiresAuthenticatedClaimContext(attempt.projectId())
            && !attempt.binding().nodeId().equals(authenticatedNodeHandle)) {
            throw new BimWorkerRemoteControlException(BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
                "worker claim requires authenticated node context");
        }
    }

    private RequestReservation reserveRequest(
        NodeRecord node,
        BimWorkerProtocolV1.Metadata metadata,
        ControlOperation operation,
        String requestDigest,
        boolean replayable
    ) {
        Instant receivedAt = clock.instant();
        boolean fresh = !metadata.sentAt().isBefore(
            receivedAt.minus(policy.maxClockSkew())
        ) && !metadata.sentAt().isAfter(
            receivedAt.plus(policy.maxClockSkew())
        );
        Optional<RequestReservation> reservation = store.reserveRequest(
            new RequestCommand(
                node.nodePk(),
                node.nodeHandle(),
                metadata.requestId(),
                operation,
                requestDigest,
                metadata.sentAt(),
                receivedAt,
                receivedAt.plus(policy.replayRetention()),
                fresh
            )
        );
        if (reservation.isEmpty()) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE,
                "worker request timestamp is outside the accepted window"
            );
        }
        RequestReservation result = reservation.orElseThrow();
        if (result.replayed() && !replayable) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.REQUEST_REPLAYED,
                "worker request has already been consumed"
            );
        }
        return result;
    }

    private static String claimTokenIdentity(
        NodeRecord node,
        BimWorkerControlContracts.AttemptClaimRequest request,
        String requestDigest
    ) {
        return node.nodeHandle()
            + ":"
            + request.metadata().requestId()
            + ":"
            + requestDigest;
    }

    private ClaimedWork claimedWork(
        BimWorkerAttemptContracts.ClaimedAttempt attempt,
        int attemptNumber
    ) {
        return new ClaimedWork(
            attempt,
            new BimWorkerControlContracts.AttemptExecutionDescriptor(
                attemptNumber,
                BimProfile.BIM_VIEW,
                BimWorkerRemoteControlPolicy.PROVIDER_ID,
                policy.configDigest(),
                policy.packagePlan()
            )
        );
    }

    private BimWorkerAttemptAccessPort.AuthorizedAttempt authorize(
        String nodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String credential
    ) {
        try {
            return access.authorize(
                new BimWorkerAttemptAccessPort.AuthorizationRequest(
                    nodeId,
                    binding,
                    credential
                )
            );
        } catch (SecurityException denied) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "worker attempt binding is no longer valid"
            );
        }
    }

    private static BimLwV2AttemptClaim claimOf(
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt
    ) {
        return new BimLwV2AttemptClaim(
            attempt.attemptId(),
            attempt.jobId(),
            attempt.binding().leaseEpoch(),
            attempt.fencingToken()
        );
    }

    private BimWorkerAttemptContracts.ClaimedAttempt claimedAttempt(
        String credential,
        BimWorkerProtocolV1.WorkerBinding binding,
        BimWorkerAttemptContracts.SourceDescriptor source,
        Instant leaseIssuedAt,
        Instant leaseExpiresAt,
        long jobId
    ) {
        BimWorkerNodeContracts.NodeCapability capability = switch (
            source.format()
        ) {
            case IFC -> BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE;
            case RVT -> BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE;
        };
        return new BimWorkerAttemptContracts.ClaimedAttempt(
            credential,
            binding.nodeId(),
            "bimjob_" + sha256("BIM_REMOTE_JOB\u0000" + jobId),
            binding.attemptHandle(),
            capability,
            binding.leaseEpoch(),
            binding.fencingTokenDigest(),
            leaseIssuedAt,
            leaseExpiresAt,
            source
        );
    }

    private void compensateFailedBinding(
        BimLwV2AttemptClaimPort.ClaimedAttempt remoteClaim
    ) {
        try {
            lifecycle.failOwnedAttempt(
                remoteClaim.claim(),
                remoteClaim.leaseOwner(),
                BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE,
                "REMOTE_BINDING_FAILED",
                "Remote worker binding could not be established safely."
            );
        } catch (RuntimeException ignored) {
            // Existing expired-attempt recovery remains the authoritative
            // fallback if this best-effort compensation loses its lease race.
        }
    }

    private static Optional<AttemptProgressCommand> progressCommand(
        BimWorkerControlContracts.ActiveAttemptHeartbeat progress,
        Instant receivedAt
    ) {
        return progress.detailPhase() == null
            ? Optional.empty()
            : Optional.of(new AttemptProgressCommand(
                progress.binding(),
                progress.detailPhase(),
                progress.progressBasisPoints(),
                progress.completedUnits(),
                progress.totalUnits(),
                progress.loadedBytes(),
                progress.totalBytes(),
                progress.observedAt(),
                receivedAt
            ));
    }

    private static Optional<AttemptProgressCommand> progressCommand(
        BimWorkerControlContracts.AttemptLeaseRenewRequest progress,
        Instant receivedAt
    ) {
        return progress.detailPhase() == null
            ? Optional.empty()
            : Optional.of(new AttemptProgressCommand(
                progress.binding(),
                progress.detailPhase(),
                progress.progressBasisPoints(),
                progress.completedUnits(),
                progress.totalUnits(),
                progress.loadedBytes(),
                progress.totalBytes(),
                progress.observedAt(),
                receivedAt
            ));
    }

    private NodeRecord requireNode(String nodeId) {
        try {
            return store.requireNode(nodeId);
        } catch (IllegalStateException missing) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_NOT_REGISTERED,
                "worker node is not registered"
            );
        }
    }

    private NodeRecord requireHeartbeatNode(String nodeId) {
        try {
            // Lock the node before replay reservation adds its FK read lock.
            // This gives concurrent heartbeats a single deterministic lock
            // order and avoids a shared-to-exclusive upgrade deadlock.
            return store.requireNodeForClaim(nodeId);
        } catch (IllegalStateException missing) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_NOT_REGISTERED,
                "worker node is not registered"
            );
        }
    }

    private NodeRecord requireRecoverableWindowsNode(String nodeId) {
        NodeRecord node = requireNode(nodeId);
        if (!List.of("ACTIVE", "PAUSED").contains(node.status())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_DRAINING,
                "worker node is not available for recovery"
            );
        }
        if (!"WINDOWS_ONE_STOP".equals(node.nodeKind())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_CAPABILITY_MISMATCH,
                "worker node cannot execute this attempt"
            );
        }
        return node;
    }

    private NodeRecord requireWindowsNodeForClaim(String nodeId) {
        NodeRecord node;
        try {
            node = store.requireNodeForClaim(nodeId);
        } catch (IllegalStateException missing) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_NOT_REGISTERED,
                "worker node is not registered"
            );
        }
        if (!List.of("ACTIVE", "PAUSED").contains(node.status())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_DRAINING,
                "worker node is not available for new attempts"
            );
        }
        if (!"WINDOWS_ONE_STOP".equals(node.nodeKind())) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_CAPABILITY_MISMATCH,
                "worker node cannot execute this attempt"
            );
        }
        return node;
    }

    private void requireClaimCapability(
        BimWorkerControlContracts.AttemptClaimRequest request,
        NodeRecord node
    ) {
        if (!policy.expectedAgentBuildDigest().equals(
            request.agentBuildDigest()
        )) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.AGENT_UPGRADE_REQUIRED,
                "worker agent upgrade is required"
            );
        }
        if (!request.capabilities().contains(
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
        ) || request.availableIfcSlots() < 1) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_CAPABILITY_MISMATCH,
                "worker node does not report an available IFC capability"
            );
        }
        if (node.maxConcurrency() < 1) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_RESOURCE_LIMIT,
                "worker node has no available execution capacity"
            );
        }
    }

    private static String leaseOwnerPrefix(String nodeHandle) {
        return "remote-" + nodeHandle.substring("bimnode_".length(), 23);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    static boolean isExactRecoveryRotationUpdateCount(int updated) {
        return updated == 1 || updated == 2;
    }

    interface ControlStore {
        default <T> T inTransaction(Supplier<T> work) {
            return Objects.requireNonNull(work, "work").get();
        }

        NodeRecord requireNode(String nodeId);

        default NodeRecord requireNodeForClaim(String nodeId) {
            return requireNode(nodeId);
        }

        default boolean hasClaimCapacity(NodeRecord node, Instant now) {
            return true;
        }

        Optional<RequestReservation> reserveRequest(RequestCommand command);

        void completeRequest(long replayId, String outcome, Long bindingId);

        Optional<ClaimReplayRecord> loadClaimReplay(
            long bindingId,
            NodeRecord node,
            String requestId,
            String requestDigest
        );

        default void recordRegistration(
            NodeRecord node,
            BimWorkerNodeContracts.CapabilityReport report,
            BimWorkerControlContracts.RegistrationDecision decision,
            Instant receivedAt
        ) { }

        default void recordHeartbeat(
            NodeRecord node,
            BimWorkerControlContracts.NodeHeartbeatRequest request,
            Instant receivedAt
        ) { }

        default boolean drainNode(
            NodeRecord node,
            BimWorkerControlContracts.NodeDrainRequest request,
            long replayId,
            Instant receivedAt
        ) {
            return true;
        }

        BoundRecord bind(BindingCommand command);

        default Instant synchronizeLease(
            BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
            int leaseSeconds
        ) {
            return attempt.leaseExpiresAt().plusSeconds(leaseSeconds);
        }

        default void recordAttemptProgress(AttemptProgressCommand command) { }

        default void closeBinding(
            BimWorkerProtocolV1.WorkerBinding binding,
            String state,
            String reason
        ) { }

        default BimWorkerControlContracts.ServerAttemptStatus authorizeTerminal(
            BimWorkerControlContracts.AttemptFinalReport report
        ) {
            return BimWorkerControlContracts.ServerAttemptStatus.CANCELED;
        }

        default CancelAckRecord acknowledgeCancellation(
            CancelAckCommand command
        ) {
            throw new UnsupportedOperationException(
                "cancellation acknowledgement is unavailable"
            );
        }

        default Optional<CancelAckRecord> loadCancellationAcknowledgement(
            long bindingId,
            CancelAckCommand command
        ) {
            return Optional.empty();
        }

        default TerminalCleanupAuthorizationRecord authorizeTerminalCleanup(
            TerminalCleanupAuthorizationCommand command
        ) {
            throw new UnsupportedOperationException(
                "terminal cleanup authorization is unavailable"
            );
        }

        default Optional<TerminalCleanupAuthorizationRecord>
            loadTerminalCleanupAuthorization(
                long bindingId,
                TerminalCleanupAuthorizationCommand command
            ) {
            return Optional.empty();
        }

        default TerminalCleanupAckRecord acknowledgeTerminalCleanup(
            TerminalCleanupAckCommand command
        ) {
            throw new UnsupportedOperationException(
                "terminal cleanup acknowledgement is unavailable"
            );
        }

        default Optional<TerminalCleanupAckRecord>
            loadTerminalCleanupAcknowledgement(
                long bindingId,
                TerminalCleanupAckCommand command
            ) {
            return Optional.empty();
        }

        default Optional<RecoveryRecord> rotateRecoveryCredential(
            String nodeId,
            BimWorkerControlContracts.RecoveryCandidate candidate,
            String credentialHash,
            Instant receivedAt,
            Instant recoveryNotBefore,
            Instant recoveryLeaseExpiresAt
        ) {
            return Optional.empty();
        }
    }

    record NodeRecord(
        long nodePk,
        String nodeHandle,
        String status,
        String nodeKind,
        int maxConcurrency
    ) { }

    record BindingCommand(
        long jobId,
        long attemptId,
        long nodePk,
        String nodeHandle,
        String attemptHandle,
        String credentialHash,
        String fenceDigest,
        long leaseEpoch,
        String leaseOwner
    ) { }

    enum ControlOperation {
        NODE_REGISTER,
        NODE_HEARTBEAT,
        NODE_DRAIN,
        ATTEMPT_CLAIM,
        ATTEMPT_HEARTBEAT,
        ATTEMPT_FINAL_STATUS,
        ATTEMPT_CANCEL_ACK,
        ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE,
        ATTEMPT_TERMINAL_CLEANUP_ACK,
        ATTEMPT_RECOVERY
    }

    record RequestCommand(
        long nodePk,
        String nodeHandle,
        String requestId,
        ControlOperation operation,
        String requestDigest,
        Instant sentAt,
        Instant receivedAt,
        Instant expiresAt,
        boolean allowCreate
    ) { }

    record RequestReservation(
        long replayId,
        boolean replayed,
        String outcome,
        Long responseBindingId
    ) { }

    record BoundRecord(
        long bindingId,
        int attemptNumber,
        Instant leaseIssuedAt,
        Instant leaseExpiresAt
    ) { }

    record ClaimReplayRecord(
        long bindingId,
        int attemptNumber,
        String attemptHandle,
        String credentialHash,
        String fenceDigest,
        long leaseEpoch,
        Instant leaseIssuedAt,
        Instant leaseExpiresAt
    ) { }

    record RecoveryRecord(
        int attemptNumber,
        Instant leaseIssuedAt,
        BimWorkerControlContracts.ServerAttemptStatus terminalStatus
    ) { }

    record AttemptProgressCommand(
        BimWorkerProtocolV1.WorkerBinding binding,
        BimWorkerControlContracts.AttemptDetailPhase detailPhase,
        Integer progressBasisPoints,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes,
        Instant observedAt,
        Instant receivedAt
    ) { }

    record CancelAckCommand(
        long replayId,
        String requestId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String credentialHash,
        String receiptHandle,
        BimWorkerControlContracts.CancellationReason reason,
        BimWorkerControlContracts.LocalAttemptPhase interruptedPhase,
        Instant acknowledgedAt,
        Instant receivedAt
    ) { }

    record CancelAckRecord(
        long bindingId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String receiptHandle,
        BimWorkerControlContracts.ServerAttemptStatus status
    ) { }

    record TerminalCleanupAuthorizationCommand(
        long replayId,
        String requestId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredentialHash,
        String authorizationHandle,
        String cleanupCredentialHash,
        Instant issuedAt,
        Instant expiresAt
    ) { }

    record TerminalCleanupAuthorizationRecord(
        long bindingId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        BimWorkerControlContracts.ServerAttemptStatus terminalStatus,
        Instant issuedAt,
        Instant expiresAt
    ) { }

    record TerminalCleanupAckCommand(
        long replayId,
        String requestId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredentialHash,
        String receiptHandle,
        BimWorkerControlContracts.AttemptCleanupResult result,
        String failureCode,
        String failureSummary,
        String evidenceDigest,
        Instant completedAt,
        Instant receivedAt
    ) { }

    record TerminalCleanupAckRecord(
        long bindingId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String receiptHandle,
        BimWorkerControlContracts.AttemptCleanupResult result
    ) { }

    private enum UnavailablePublicationCleanupStore
        implements BimWorkerPublicationCleanupStorePort {
        INSTANCE;

        @Override
        public PublicationSnapshot status(StatusQuery query) {
            throw unavailable();
        }

        @Override
        public IssuedAuthorization issue(IssueCommand command) {
            throw unavailable();
        }

        @Override
        public Acknowledgement acknowledge(AcknowledgeCommand command) {
            throw unavailable();
        }

        private static UnsupportedOperationException unavailable() {
            return new UnsupportedOperationException(
                "publication cleanup authorization is unavailable"
            );
        }
    }

    private static final class JdbcControlStore implements ControlStore {

        private final NamedParameterJdbcTemplate jdbc;
        private final TransactionTemplate transactions;

        private JdbcControlStore(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
            this.transactions = new TransactionTemplate(
                new DataSourceTransactionManager(Objects.requireNonNull(
                    jdbc.getJdbcTemplate().getDataSource(),
                    "jdbc data source"
                ))
            );
            // Attempt claiming runs in a separate REQUIRES_NEW transaction.
            // READ_COMMITTED is required so this control transaction can see
            // the newly committed RUNNING attempt before binding it to the
            // remote node. MySQL's default REPEATABLE_READ would retain the
            // pre-claim snapshot and make the safe binding predicate miss.
            this.transactions.setIsolationLevel(
                TransactionDefinition.ISOLATION_READ_COMMITTED
            );
        }

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            T result = transactions.execute(status ->
                Objects.requireNonNull(work, "work").get()
            );
            return Objects.requireNonNull(result, "transaction result");
        }

        @Override
        public NodeRecord requireNode(String nodeId) {
            List<NodeRecord> rows = jdbc.query("""
                SELECT id, node_handle, status, node_kind, max_concurrency
                FROM visualization_bim_worker_nodes
                WHERE node_handle = :nodeHandle
                """, Map.of("nodeHandle", nodeId), (row, ignored) ->
                    new NodeRecord(
                        row.getLong("id"),
                        row.getString("node_handle"),
                        row.getString("status"),
                        row.getString("node_kind"),
                        row.getInt("max_concurrency")
                    ));
            if (rows.size() != 1) {
                throw new IllegalStateException("worker node is unavailable");
            }
            return rows.getFirst();
        }

        @Override
        public NodeRecord requireNodeForClaim(String nodeId) {
            List<NodeRecord> rows = jdbc.query("""
                SELECT id, node_handle, status, node_kind, max_concurrency
                FROM visualization_bim_worker_nodes
                WHERE node_handle = :nodeHandle
                FOR UPDATE
                """, Map.of("nodeHandle", nodeId), (row, ignored) ->
                    new NodeRecord(
                        row.getLong("id"),
                        row.getString("node_handle"),
                        row.getString("status"),
                        row.getString("node_kind"),
                        row.getInt("max_concurrency")
                    ));
            if (rows.size() != 1) {
                throw new IllegalStateException("worker node is unavailable");
            }
            return rows.getFirst();
        }

        @Override
        public boolean hasClaimCapacity(NodeRecord node, Instant now) {
            Integer active = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM visualization_bim_worker_attempt_bindings
                WHERE node_id = :nodePk
                  AND state = 'ACTIVE'
                  AND lease_expires_at > :now
                """, Map.of(
                    "nodePk", node.nodePk(),
                    "now", now
                ), Integer.class);
            return active != null && active < node.maxConcurrency();
        }

        @Override
        public Optional<RequestReservation> reserveRequest(
            RequestCommand command
        ) {
            if (command.allowCreate()) {
                jdbc.update("""
                    DELETE FROM visualization_bim_worker_request_replays
                    WHERE request_id = :requestId
                      AND expires_at <= :receivedAt
                    """, Map.of(
                        "requestId", command.requestId(),
                        "receivedAt", command.receivedAt()
                    ));
            }
            int inserted = command.allowCreate() ? jdbc.update("""
                INSERT IGNORE INTO visualization_bim_worker_request_replays (
                    node_id, request_id, operation, request_digest,
                    sent_at, received_at, expires_at
                ) VALUES (
                    :nodePk, :requestId, :operation, :requestDigest,
                    :sentAt, :receivedAt, :expiresAt
                )
                """, new MapSqlParameterSource()
                    .addValue("nodePk", command.nodePk())
                    .addValue("requestId", command.requestId())
                    .addValue("operation", command.operation().name())
                    .addValue("requestDigest", command.requestDigest())
                    .addValue("sentAt", command.sentAt())
                    .addValue("receivedAt", command.receivedAt())
                    .addValue("expiresAt", command.expiresAt())) : 0;
            List<RequestReplayRow> rows = jdbc.query("""
                SELECT replay.id, replay.node_id, node.node_handle,
                       replay.operation, replay.request_digest,
                       replay.control_outcome, replay.response_binding_id
                FROM visualization_bim_worker_request_replays replay
                JOIN visualization_bim_worker_nodes node
                  ON node.id = replay.node_id
                WHERE replay.request_id = :requestId
                  AND replay.expires_at > :receivedAt
                """, Map.of(
                    "requestId", command.requestId(),
                    "receivedAt", command.receivedAt()
                ), (row, ignored) -> new RequestReplayRow(
                    row.getLong("id"),
                    row.getLong("node_id"),
                    row.getString("node_handle"),
                    row.getString("operation"),
                    row.getString("request_digest"),
                    row.getString("control_outcome"),
                    nullableLong(row, "response_binding_id")
                ));
            if (rows.isEmpty()) return Optional.empty();
            if (rows.size() != 1) {
                throw new IllegalStateException(
                    "worker replay identity is not unique"
                );
            }
            RequestReplayRow row = rows.getFirst();
            if (row.nodePk() != command.nodePk()
                || !row.nodeHandle().equals(command.nodeHandle())
                || !row.operation().equals(command.operation().name())
                || !Objects.equals(
                    row.requestDigest(),
                    command.requestDigest()
                )) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.REQUEST_REPLAYED,
                    "worker request identity was reused with different content"
                );
            }
            if (inserted == 0 && row.outcome() == null) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
                    "worker request outcome is not safely recoverable"
                );
            }
            return Optional.of(new RequestReservation(
                row.replayId(),
                inserted == 0,
                row.outcome(),
                row.responseBindingId()
            ));
        }

        @Override
        public void completeRequest(
            long replayId,
            String outcome,
            Long bindingId
        ) {
            if (!List.of(
                "CONSUMED", "NO_WORK", "CLAIMED", "DRAINED",
                "RECOVERED", "CANCEL_ACKED", "CLEANUP_ALLOWED",
                "CLEANUP_ACKED"
            ).contains(outcome)) {
                throw new IllegalArgumentException(
                    "invalid remote control replay outcome"
                );
            }
            boolean requiresBinding = List.of(
                "CLAIMED", "CANCEL_ACKED", "CLEANUP_ALLOWED",
                "CLEANUP_ACKED"
            ).contains(outcome);
            if (requiresBinding != (bindingId != null)) {
                throw new IllegalArgumentException(
                    "remote control replay binding shape is invalid"
                );
            }
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_request_replays
                SET control_outcome = :outcome,
                    response_binding_id = :bindingId,
                    row_version = row_version + 1
                WHERE id = :replayId
                  AND control_outcome IS NULL
                """, new MapSqlParameterSource()
                    .addValue("outcome", outcome)
                    .addValue("bindingId", bindingId)
                    .addValue("replayId", replayId));
            if (updated != 1) {
                throw new IllegalStateException(
                    "worker control request could not be completed exactly once"
                );
            }
        }

        @Override
        public Optional<ClaimReplayRecord> loadClaimReplay(
            long bindingId,
            NodeRecord node,
            String requestId,
            String requestDigest
        ) {
            List<ClaimReplayRecord> rows = jdbc.query("""
                SELECT binding.id, attempt.attempt_no,
                       binding.attempt_handle, binding.credential_hash,
                       binding.fencing_token_digest,
                       binding.attempt_lease_epoch,
                       attempt.started_at, binding.lease_expires_at
                FROM visualization_bim_worker_request_replays replay
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.id = replay.response_binding_id
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                WHERE replay.id = :replayId
                  AND replay.request_id = :requestId
                  AND replay.request_digest = :requestDigest
                  AND replay.operation = 'ATTEMPT_CLAIM'
                  AND replay.control_outcome = 'CLAIMED'
                  AND replay.response_binding_id = :bindingId
                  AND replay.node_id = :nodePk
                  AND binding.node_id = :nodePk
                """, new MapSqlParameterSource()
                    .addValue("replayId", findReplayId(requestId))
                    .addValue("requestId", requestId)
                    .addValue("requestDigest", requestDigest)
                    .addValue("bindingId", bindingId)
                    .addValue("nodePk", node.nodePk()),
                (row, ignored) -> new ClaimReplayRecord(
                    row.getLong("id"),
                    row.getInt("attempt_no"),
                    row.getString("attempt_handle"),
                    row.getString("credential_hash"),
                    row.getString("fencing_token_digest"),
                    row.getLong("attempt_lease_epoch"),
                    instant(row, "started_at"),
                    instant(row, "lease_expires_at")
                ));
            return rows.size() == 1
                ? Optional.of(rows.getFirst())
                : Optional.empty();
        }

        private long findReplayId(String requestId) {
            Long replayId = jdbc.queryForObject("""
                SELECT id
                FROM visualization_bim_worker_request_replays
                WHERE request_id = :requestId
                """, Map.of("requestId", requestId), Long.class);
            if (replayId == null) {
                throw new IllegalStateException(
                    "worker replay identity is unavailable"
                );
            }
            return replayId;
        }

        @Override
        public void recordRegistration(
            NodeRecord node,
            BimWorkerNodeContracts.CapabilityReport report,
            BimWorkerControlContracts.RegistrationDecision decision,
            Instant receivedAt
        ) {
            jdbc.update("""
                UPDATE visualization_bim_worker_nodes
                SET last_seen_at = :receivedAt,
                    row_version = row_version + 1
                WHERE id = :nodeId AND node_handle = :nodeHandle
                """, new MapSqlParameterSource()
                .addValue("receivedAt", receivedAt)
                .addValue("nodeId", node.nodePk())
                .addValue("nodeHandle", node.nodeHandle()));
        }

        @Override
        public void recordHeartbeat(
            NodeRecord node,
            BimWorkerControlContracts.NodeHeartbeatRequest request,
            Instant receivedAt
        ) {
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_nodes
                SET last_seen_at = :receivedAt,
                    row_version = row_version + 1
                WHERE id = :nodePk
                  AND node_handle = :nodeHandle
                  AND status = 'ACTIVE'
                """, new MapSqlParameterSource()
                .addValue("receivedAt", receivedAt)
                .addValue("nodePk", node.nodePk())
                .addValue("nodeHandle", node.nodeHandle()));
            if (updated != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.NODE_DRAINING,
                    "worker node is no longer active"
                );
            }
            for (BimWorkerControlContracts.ActiveAttemptHeartbeat attempt
                : request.attempts()) {
                Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM visualization_bim_worker_attempt_bindings binding
                    JOIN visualization_bim_worker_nodes worker
                      ON worker.id = binding.node_id
                    JOIN visualization_bim_lw_attempts attempt
                      ON attempt.id = binding.attempt_id
                     AND attempt.job_id = binding.job_id
                    WHERE worker.id = :nodePk
                      AND worker.node_handle = :nodeHandle
                      AND worker.status = 'ACTIVE'
                      AND binding.attempt_handle = :attemptHandle
                      AND binding.state = 'ACTIVE'
                      AND binding.attempt_lease_epoch = :leaseEpoch
                      AND binding.fencing_token_digest = :fenceDigest
                      AND binding.lease_expires_at > :receivedAt
                      AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                      AND attempt.lease_epoch = binding.attempt_lease_epoch
                      AND SHA2(attempt.fencing_token, 256) =
                          binding.fencing_token_digest
                      AND attempt.lease_expires_at > :receivedAt
                    """, new MapSqlParameterSource()
                    .addValue("nodePk", node.nodePk())
                    .addValue("nodeHandle", node.nodeHandle())
                    .addValue(
                        "attemptHandle",
                        attempt.binding().attemptHandle()
                    )
                    .addValue("leaseEpoch", attempt.binding().leaseEpoch())
                    .addValue(
                        "fenceDigest",
                        attempt.binding().fencingTokenDigest()
                    )
                    .addValue("receivedAt", receivedAt), Integer.class);
                if (count == null || count != 1) {
                    throw new BimWorkerRemoteControlException(
                        BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                        "worker attempt binding is no longer valid"
                    );
                }
            }
        }

        @Override
        public boolean drainNode(
            NodeRecord node,
            BimWorkerControlContracts.NodeDrainRequest request,
            long replayId,
            Instant receivedAt
        ) {
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_nodes
                SET status = 'PAUSED',
                    row_version = row_version + 1,
                    last_seen_at = :receivedAt
                WHERE id = :nodePk
                  AND node_handle = :nodeHandle
                  AND status IN ('ACTIVE', 'PAUSED')
                """, new MapSqlParameterSource()
                .addValue("receivedAt", receivedAt)
                .addValue("nodePk", node.nodePk())
                .addValue("nodeHandle", node.nodeHandle()));
            if (updated != 1) return false;
            jdbc.update("""
                INSERT INTO visualization_bim_worker_node_drain_events (
                    node_id, request_replay_id, mode, reason, requested_at
                ) VALUES (
                    :nodePk, :replayId, :mode, :reason, :requestedAt
                )
                """, new MapSqlParameterSource()
                .addValue("nodePk", node.nodePk())
                .addValue("replayId", replayId)
                .addValue("mode", request.mode().name())
                .addValue("reason", request.reason().name())
                .addValue("requestedAt", receivedAt));
            return true;
        }

        @Override
        public BoundRecord bind(BindingCommand command) {
            try {
                int inserted = jdbc.update("""
                    INSERT INTO visualization_bim_worker_attempt_bindings (
                        job_id, attempt_id, project_id, node_id,
                        attempt_handle, credential_hash,
                        fencing_token_digest, attempt_lease_epoch,
                        lease_owner, lease_expires_at, state
                    )
                    SELECT attempt.job_id, attempt.id, job.project_id, node.id,
                           :attemptHandle, :credentialHash, :fenceDigest,
                           attempt.lease_epoch, attempt.lease_owner,
                           attempt.lease_expires_at, 'ACTIVE'
                    FROM visualization_bim_lw_attempts attempt
                    JOIN visualization_bim_lw_jobs job
                      ON job.id = attempt.job_id
                    JOIN visualization_bim_worker_nodes node
                      ON node.id = :nodePk
                     AND node.node_handle = :nodeHandle
                    WHERE attempt.id = :attemptId
                      AND attempt.job_id = :jobId
                      AND attempt.status = 'RUNNING'
                      AND attempt.lease_epoch = :leaseEpoch
                      AND attempt.lease_owner = :leaseOwner
                      AND SHA2(attempt.fencing_token, 256) = :fenceDigest
                      AND attempt.lease_expires_at > UTC_TIMESTAMP(6)
                      AND node.status = 'ACTIVE'
                      AND node.node_kind = 'WINDOWS_ONE_STOP'
                      AND (
                          SELECT COUNT(*)
                          FROM visualization_bim_worker_attempt_bindings active
                          WHERE active.node_id = node.id
                            AND active.state = 'ACTIVE'
                            AND active.lease_expires_at > UTC_TIMESTAMP(6)
                      ) < node.max_concurrency
                    """, bindingParameters(command));
                if (inserted != 1) {
                    throw new IllegalStateException(
                        "worker binding lost its claim or capacity race"
                    );
                }
            } catch (DataIntegrityViolationException conflict) {
                throw new IllegalStateException(
                    "worker attempt already has an active binding",
                    conflict
                );
            }
            List<BoundRecord> rows = jdbc.query("""
                SELECT binding.id, attempt.attempt_no,
                       attempt.started_at,
                       binding.lease_expires_at
                FROM visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                WHERE binding.attempt_handle = :attemptHandle
                  AND binding.node_id = :nodePk
                  AND binding.state = 'ACTIVE'
                """, bindingParameters(command), (row, ignored) ->
                    new BoundRecord(
                        row.getLong("id"),
                        row.getInt("attempt_no"),
                        instant(row, "started_at"),
                        instant(row, "lease_expires_at")
                    ));
            if (rows.size() != 1) {
                throw new IllegalStateException(
                    "worker binding could not be read after insertion"
                );
            }
            return rows.getFirst();
        }

        @Override
        public Instant synchronizeLease(
            BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
            int leaseSeconds
        ) {
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                SET binding.lease_expires_at = attempt.lease_expires_at,
                    binding.row_version = binding.row_version + 1
                WHERE binding.attempt_handle = :attemptHandle
                  AND node.node_handle = :nodeHandle
                  AND binding.state = 'ACTIVE'
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND attempt.lease_epoch = binding.attempt_lease_epoch
                  AND SHA2(attempt.fencing_token, 256) =
                      binding.fencing_token_digest
                  AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND attempt.lease_expires_at > UTC_TIMESTAMP(6)
                """, bindingParameters(attempt.binding()));
            if (updated != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.LEASE_EPOCH_MISMATCH,
                    "worker attempt lease could not be renewed"
                );
            }
            return jdbc.queryForObject("""
                SELECT lease_expires_at
                FROM visualization_bim_worker_attempt_bindings
                WHERE attempt_handle = :attemptHandle
                  AND state = 'ACTIVE'
                """, Map.of(
                    "attemptHandle",
                    attempt.binding().attemptHandle()
                ), (row, ignored) -> instant(row, "lease_expires_at"));
        }

        @Override
        public void recordAttemptProgress(AttemptProgressCommand command) {
            MapSqlParameterSource binding = bindingParameters(command.binding())
                .addValue("receivedAt", command.receivedAt());
            List<AttemptProgressRow> rows = jdbc.query("""
                SELECT attempt.id, attempt.job_id,
                       attempt.progress_row_version,
                       attempt.detail_phase,
                       attempt.progress_basis_points,
                       attempt.progress_completed_units,
                       attempt.progress_total_units,
                       attempt.progress_loaded_bytes,
                       attempt.progress_total_bytes,
                       attempt.progress_observed_at
                FROM visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                WHERE node.node_handle = :nodeHandle
                  AND node.status = 'ACTIVE'
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.state = 'ACTIVE'
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND binding.lease_expires_at > :receivedAt
                  AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND attempt.lease_epoch = binding.attempt_lease_epoch
                  AND SHA2(attempt.fencing_token, 256) =
                      binding.fencing_token_digest
                  AND attempt.lease_expires_at > :receivedAt
                FOR UPDATE
                """, binding, (row, ignored) -> new AttemptProgressRow(
                    row.getLong("id"),
                    row.getLong("job_id"),
                    row.getLong("progress_row_version"),
                    progress(row)
                ));
            if (rows.size() != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.LEASE_EPOCH_MISMATCH,
                    "worker attempt progress lost its exact lease"
                );
            }
            AttemptProgressRow current = rows.getFirst();
            BimWorkerAttemptProgressPolicy.Progress next = new
                BimWorkerAttemptProgressPolicy.Progress(
                    command.detailPhase(),
                    command.progressBasisPoints(),
                    command.completedUnits(),
                    command.totalUnits(),
                    command.loadedBytes(),
                    command.totalBytes(),
                    command.observedAt()
                );
            BimWorkerAttemptProgressPolicy.Decision decision =
                BimWorkerAttemptProgressPolicy.decide(
                    current.progress(),
                    next
                );
            if (decision == BimWorkerAttemptProgressPolicy.Decision.IDEMPOTENT) {
                return;
            }
            int updated = jdbc.update("""
                UPDATE visualization_bim_lw_attempts
                SET detail_phase = :detailPhase,
                    progress_basis_points = :progressBasisPoints,
                    progress_completed_units = :completedUnits,
                    progress_total_units = :totalUnits,
                    progress_loaded_bytes = :loadedBytes,
                    progress_total_bytes = :totalBytes,
                    progress_observed_at = :observedAt,
                    progress_row_version = progress_row_version + 1,
                    progress_updated_at = :receivedAt
                WHERE id = :attemptId
                  AND job_id = :jobId
                  AND status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND lease_epoch = :leaseEpoch
                  AND SHA2(fencing_token, 256) = :fenceDigest
                  AND lease_expires_at > :receivedAt
                  AND progress_row_version = :progressRowVersion
                """, binding
                .addValue("attemptId", current.attemptId())
                .addValue("jobId", current.jobId())
                .addValue("progressRowVersion", current.rowVersion())
                .addValue("detailPhase", command.detailPhase().name())
                .addValue(
                    "progressBasisPoints",
                    command.progressBasisPoints()
                )
                .addValue("completedUnits", command.completedUnits())
                .addValue("totalUnits", command.totalUnits())
                .addValue("loadedBytes", command.loadedBytes())
                .addValue("totalBytes", command.totalBytes())
                .addValue("observedAt", next.observedAt()));
            if (updated != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.LEASE_EPOCH_MISMATCH,
                    "worker attempt progress lost its concurrency fence"
                );
            }
        }

        @Override
        public void closeBinding(
            BimWorkerProtocolV1.WorkerBinding binding,
            String state,
            String reason
        ) {
            if (!List.of("REVOKED", "EXPIRED", "SUPERSEDED").contains(state)) {
                throw new IllegalArgumentException("invalid binding terminal state");
            }
            boolean revoked = "REVOKED".equals(state);
            jdbc.update("""
                UPDATE visualization_bim_worker_attempt_bindings
                SET state = :state,
                    revoked_at = CASE
                        WHEN :revoked THEN UTC_TIMESTAMP(6) ELSE NULL
                    END,
                    revocation_reason_code =
                        CASE WHEN :revoked THEN :reason ELSE NULL END,
                    row_version = row_version + 1
                WHERE attempt_handle = :attemptHandle
                  AND node_id = (
                      SELECT id FROM visualization_bim_worker_nodes
                      WHERE node_handle = :nodeHandle
                  )
                  AND attempt_lease_epoch = :leaseEpoch
                  AND fencing_token_digest = :fenceDigest
                  AND state = 'ACTIVE'
                """, new MapSqlParameterSource()
                .addValue("state", state)
                .addValue("revoked", revoked)
                .addValue("reason", normalizedReason(reason))
                .addValue("attemptHandle", binding.attemptHandle())
                .addValue("nodeHandle", binding.nodeId())
                .addValue("leaseEpoch", binding.leaseEpoch())
                .addValue("fenceDigest", binding.fencingTokenDigest()));
        }

        @Override
        public BimWorkerControlContracts.ServerAttemptStatus authorizeTerminal(
            BimWorkerControlContracts.AttemptFinalReport report
        ) {
            List<String> statuses = jdbc.queryForList("""
                SELECT attempt.status
                FROM visualization_bim_lw_attempts attempt
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.attempt_id = attempt.id
                 AND binding.job_id = attempt.job_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                WHERE binding.attempt_handle = :attemptHandle
                  AND node.node_handle = :nodeHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND binding.credential_hash = :credentialHash
                  AND node.status IN ('ACTIVE', 'PAUSED')
                  AND node.revoked_at IS NULL
                  AND binding.state IN (
                      'ACTIVE', 'EXPIRED', 'SUPERSEDED'
                  )
                  AND attempt.lease_epoch = binding.attempt_lease_epoch
                  AND SHA2(attempt.fencing_token, 256) =
                      binding.fencing_token_digest
                  AND attempt.status IN (
                      'SUCCEEDED', 'RETRYABLE_FAILED', 'FINAL_FAILED',
                      'OUTCOME_UNKNOWN', 'CANCELED', 'SUPERSEDED'
                  )
                """, new MapSqlParameterSource()
                .addValue(
                    "attemptHandle",
                    report.binding().attemptHandle()
                )
                .addValue("nodeHandle", report.binding().nodeId())
                .addValue("leaseEpoch", report.binding().leaseEpoch())
                .addValue(
                    "fenceDigest",
                    report.binding().fencingTokenDigest()
                )
                .addValue(
                    "credentialHash",
                    sha256(report.attemptCredential())
                ), String.class);
            if (statuses.size() != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.ATTEMPT_NOT_AVAILABLE,
                    "worker attempt status is unavailable"
                );
            }
            BimWorkerControlContracts.ServerAttemptStatus status;
            try {
                status = BimWorkerControlContracts.ServerAttemptStatus.valueOf(
                    statuses.getFirst()
                );
            } catch (IllegalArgumentException unsupported) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.ATTEMPT_NOT_RUNNING,
                    "worker attempt is not in a supported terminal state"
                );
            }
            if (!status.terminal()) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.ATTEMPT_NOT_RUNNING,
                    "worker attempt is not terminal"
                );
            }
            return status;
        }

        @Override
        public CancelAckRecord acknowledgeCancellation(
            CancelAckCommand command
        ) {
            int inserted;
            try {
                inserted = jdbc.update("""
                    INSERT INTO
                        visualization_bim_worker_attempt_cancel_acknowledgements (
                            request_replay_id, binding_id, job_id, attempt_id,
                            project_id, node_id, receipt_handle, reason,
                            interrupted_phase, acknowledged_at, received_at
                        )
                    SELECT :replayId, binding.id, binding.job_id,
                           binding.attempt_id, binding.project_id,
                           binding.node_id, :receiptHandle, :reason,
                           :interruptedPhase, :acknowledgedAt, :receivedAt
                    FROM visualization_bim_worker_attempt_bindings binding
                    JOIN visualization_bim_worker_nodes node
                      ON node.id = binding.node_id
                    JOIN visualization_bim_lw_attempts attempt
                      ON attempt.id = binding.attempt_id
                     AND attempt.job_id = binding.job_id
                    WHERE node.node_handle = :nodeHandle
                      AND node.status IN ('ACTIVE', 'PAUSED')
                      AND binding.attempt_handle = :attemptHandle
                      AND binding.attempt_lease_epoch = :leaseEpoch
                      AND binding.fencing_token_digest = :fenceDigest
                      AND binding.credential_hash = :credentialHash
                      AND attempt.lease_epoch = binding.attempt_lease_epoch
                      AND SHA2(attempt.fencing_token, 256) =
                          binding.fencing_token_digest
                      AND attempt.status = 'CANCELED'
                    """, cancelAckParameters(command));
            } catch (DataIntegrityViolationException conflict) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.REQUEST_REPLAYED,
                    "worker cancellation was already acknowledged"
                );
            }
            if (inserted != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                    "worker cancellation binding is no longer valid"
                );
            }
            jdbc.update("""
                UPDATE visualization_bim_worker_attempt_bindings
                SET state = 'REVOKED',
                    revoked_at = COALESCE(revoked_at, :receivedAt),
                    revocation_reason_code = :reason,
                    row_version = row_version + 1
                WHERE attempt_handle = :attemptHandle
                  AND node_id = (
                      SELECT id FROM visualization_bim_worker_nodes
                      WHERE node_handle = :nodeHandle
                  )
                  AND attempt_lease_epoch = :leaseEpoch
                  AND fencing_token_digest = :fenceDigest
                  AND credential_hash = :credentialHash
                  AND state = 'ACTIVE'
                """, cancelAckParameters(command));
            return loadCancellationAcknowledgementByReplay(command)
                .orElseThrow(() -> new IllegalStateException(
                    "worker cancellation acknowledgement was not persisted"
                ));
        }

        @Override
        public Optional<CancelAckRecord> loadCancellationAcknowledgement(
            long bindingId,
            CancelAckCommand command
        ) {
            return loadCancellationAcknowledgementByReplay(command).filter(
                record -> record.bindingId() == bindingId
            );
        }

        private Optional<CancelAckRecord>
            loadCancellationAcknowledgementByReplay(CancelAckCommand command) {
            List<CancelAckRecord> rows = jdbc.query("""
                SELECT ack.binding_id, binding.attempt_handle,
                       node.node_handle, binding.attempt_lease_epoch,
                       binding.fencing_token_digest, ack.receipt_handle
                FROM visualization_bim_worker_attempt_cancel_acknowledgements ack
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.id = ack.binding_id
                 AND binding.job_id = ack.job_id
                 AND binding.attempt_id = ack.attempt_id
                 AND binding.project_id = ack.project_id
                 AND binding.node_id = ack.node_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                WHERE ack.request_replay_id = :replayId
                  AND ack.receipt_handle = :receiptHandle
                  AND node.node_handle = :nodeHandle
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND binding.credential_hash = :credentialHash
                """, cancelAckParameters(command), (row, ignored) ->
                    new CancelAckRecord(
                        row.getLong("binding_id"),
                        new BimWorkerProtocolV1.WorkerBinding(
                            row.getString("node_handle"),
                            row.getString("attempt_handle"),
                            row.getLong("attempt_lease_epoch"),
                            row.getString("fencing_token_digest")
                        ),
                        row.getString("receipt_handle"),
                        BimWorkerControlContracts.ServerAttemptStatus.CANCELED
                    )
                );
            return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
        }

        private static MapSqlParameterSource cancelAckParameters(
            CancelAckCommand command
        ) {
            return bindingParameters(command.binding())
                .addValue("replayId", command.replayId())
                .addValue("credentialHash", command.credentialHash())
                .addValue("receiptHandle", command.receiptHandle())
                .addValue("reason", command.reason().name())
                .addValue("interruptedPhase", command.interruptedPhase().name())
                .addValue("acknowledgedAt", command.acknowledgedAt())
                .addValue("receivedAt", command.receivedAt());
        }

        @Override
        public TerminalCleanupAuthorizationRecord authorizeTerminalCleanup(
            TerminalCleanupAuthorizationCommand command
        ) {
            jdbc.update("""
                UPDATE visualization_bim_worker_terminal_cleanup_authorizations
                    authorization
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.id = authorization.binding_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                SET authorization.state = 'EXPIRED',
                    authorization.row_version = authorization.row_version + 1
                WHERE node.node_handle = :nodeHandle
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND binding.credential_hash = :attemptCredentialHash
                  AND authorization.state = 'ISSUED'
                  AND (
                      authorization.expires_at <= :issuedAt
                      OR authorization.request_replay_id <> :replayId
                  )
                """, terminalCleanupAuthorizationParameters(command));
            int inserted;
            try {
                inserted = jdbc.update("""
                    INSERT INTO
                        visualization_bim_worker_terminal_cleanup_authorizations (
                            request_replay_id, binding_id, job_id, attempt_id,
                            project_id, node_id, authorization_handle,
                            cleanup_credential_hash, terminal_status, state,
                            issued_at, expires_at
                        )
                    SELECT :replayId, binding.id, binding.job_id,
                           binding.attempt_id, binding.project_id,
                           binding.node_id, :authorizationHandle,
                           :cleanupCredentialHash, attempt.status, 'ISSUED',
                           :issuedAt, :expiresAt
                    FROM visualization_bim_worker_attempt_bindings binding
                    JOIN visualization_bim_worker_nodes node
                      ON node.id = binding.node_id
                    JOIN visualization_bim_lw_attempts attempt
                      ON attempt.id = binding.attempt_id
                     AND attempt.job_id = binding.job_id
                    WHERE node.node_handle = :nodeHandle
                      AND node.status IN ('ACTIVE', 'PAUSED')
                      AND binding.attempt_handle = :attemptHandle
                      AND binding.attempt_lease_epoch = :leaseEpoch
                      AND binding.fencing_token_digest = :fenceDigest
                      AND binding.credential_hash = :attemptCredentialHash
                      AND (
                        attempt.lease_epoch = binding.attempt_lease_epoch
                        OR (
                          attempt.status = 'RETRYABLE_FAILED'
                          AND attempt.failure_code = 'LEASE_EXPIRED'
                          AND attempt.lease_epoch =
                              binding.attempt_lease_epoch + 1
                        )
                      )
                      AND SHA2(attempt.fencing_token, 256) =
                          binding.fencing_token_digest
                      AND attempt.status IN (
                          'RETRYABLE_FAILED', 'FINAL_FAILED', 'CANCELED'
                      )
                      AND NOT EXISTS (
                          SELECT 1
                          FROM visualization_bim_worker_upload_publications pub
                          WHERE pub.job_id = binding.job_id
                            AND pub.attempt_id = binding.attempt_id
                            AND pub.state <> 'REJECTED'
                      )
                    """, terminalCleanupAuthorizationParameters(command));
            } catch (DataIntegrityViolationException conflict) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                    "terminal cleanup authorization already exists"
                );
            }
            if (inserted != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                    "only an unpublished failed or canceled attempt can be cleaned"
                );
            }
            return loadTerminalCleanupAuthorizationByReplay(command)
                .orElseThrow(() -> new IllegalStateException(
                    "terminal cleanup authorization was not persisted"
                ));
        }

        @Override
        public Optional<TerminalCleanupAuthorizationRecord>
            loadTerminalCleanupAuthorization(
                long bindingId,
                TerminalCleanupAuthorizationCommand command
            ) {
            return loadTerminalCleanupAuthorizationByReplay(command).filter(
                record -> record.bindingId() == bindingId
            );
        }

        private Optional<TerminalCleanupAuthorizationRecord>
            loadTerminalCleanupAuthorizationByReplay(
                TerminalCleanupAuthorizationCommand command
            ) {
            List<TerminalCleanupAuthorizationRecord> rows = jdbc.query("""
                SELECT authorization.binding_id, binding.attempt_handle,
                       node.node_handle, binding.attempt_lease_epoch,
                       binding.fencing_token_digest,
                       authorization.authorization_handle,
                       authorization.terminal_status,
                       authorization.issued_at, authorization.expires_at
                FROM visualization_bim_worker_terminal_cleanup_authorizations
                    authorization
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.id = authorization.binding_id
                 AND binding.job_id = authorization.job_id
                 AND binding.attempt_id = authorization.attempt_id
                 AND binding.project_id = authorization.project_id
                 AND binding.node_id = authorization.node_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                WHERE authorization.request_replay_id = :replayId
                  AND authorization.authorization_handle = :authorizationHandle
                  AND authorization.cleanup_credential_hash =
                      :cleanupCredentialHash
                  AND node.node_handle = :nodeHandle
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND binding.credential_hash = :attemptCredentialHash
                """, terminalCleanupAuthorizationParameters(command),
                (row, ignored) -> new TerminalCleanupAuthorizationRecord(
                    row.getLong("binding_id"),
                    new BimWorkerProtocolV1.WorkerBinding(
                        row.getString("node_handle"),
                        row.getString("attempt_handle"),
                        row.getLong("attempt_lease_epoch"),
                        row.getString("fencing_token_digest")
                    ),
                    row.getString("authorization_handle"),
                    BimWorkerControlContracts.ServerAttemptStatus.valueOf(
                        row.getString("terminal_status")
                    ),
                    instant(row, "issued_at"),
                    instant(row, "expires_at")
                ));
            return rows.size() == 1
                ? Optional.of(rows.getFirst())
                : Optional.empty();
        }

        @Override
        public TerminalCleanupAckRecord acknowledgeTerminalCleanup(
            TerminalCleanupAckCommand command
        ) {
            int inserted;
            try {
                inserted = jdbc.update("""
                    INSERT INTO
                        visualization_bim_worker_terminal_cleanup_acknowledgements (
                            request_replay_id, authorization_id, binding_id,
                            job_id, attempt_id, project_id, node_id,
                            receipt_handle, result, failure_code,
                            failure_summary, evidence_digest, completed_at,
                            received_at
                        )
                    SELECT :replayId, authorization.id,
                           authorization.binding_id, authorization.job_id,
                           authorization.attempt_id, authorization.project_id,
                           authorization.node_id, :receiptHandle, :result,
                           :failureCode, :failureSummary, :evidenceDigest,
                           :completedAt, :receivedAt
                    FROM visualization_bim_worker_terminal_cleanup_authorizations
                        authorization
                    JOIN visualization_bim_worker_attempt_bindings binding
                      ON binding.id = authorization.binding_id
                     AND binding.job_id = authorization.job_id
                     AND binding.attempt_id = authorization.attempt_id
                     AND binding.project_id = authorization.project_id
                     AND binding.node_id = authorization.node_id
                    JOIN visualization_bim_worker_nodes node
                      ON node.id = binding.node_id
                    JOIN visualization_bim_lw_attempts attempt
                      ON attempt.id = binding.attempt_id
                     AND attempt.job_id = binding.job_id
                    WHERE node.node_handle = :nodeHandle
                      AND node.status IN ('ACTIVE', 'PAUSED')
                      AND binding.attempt_handle = :attemptHandle
                      AND binding.attempt_lease_epoch = :leaseEpoch
                      AND binding.fencing_token_digest = :fenceDigest
                      AND authorization.authorization_handle =
                          :authorizationHandle
                      AND authorization.cleanup_credential_hash =
                          :cleanupCredentialHash
                      AND authorization.state = 'ISSUED'
                      AND authorization.expires_at > :receivedAt
                      AND (
                        attempt.lease_epoch = binding.attempt_lease_epoch
                        OR (
                          attempt.status = 'RETRYABLE_FAILED'
                          AND attempt.failure_code = 'LEASE_EXPIRED'
                          AND attempt.lease_epoch =
                              binding.attempt_lease_epoch + 1
                        )
                      )
                      AND SHA2(attempt.fencing_token, 256) =
                          binding.fencing_token_digest
                      AND attempt.status = authorization.terminal_status
                      AND attempt.status IN (
                          'RETRYABLE_FAILED', 'FINAL_FAILED', 'CANCELED'
                      )
                      AND NOT EXISTS (
                          SELECT 1
                          FROM visualization_bim_worker_upload_publications pub
                          WHERE pub.job_id = binding.job_id
                            AND pub.attempt_id = binding.attempt_id
                            AND pub.state <> 'REJECTED'
                      )
                    """, terminalCleanupAckParameters(command));
            } catch (DataIntegrityViolationException conflict) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.CLEANUP_ACK_REPLAYED,
                    "terminal cleanup was already acknowledged"
                );
            }
            if (inserted != 1) {
                throw new BimWorkerRemoteControlException(
                    BimWorkerErrorCode.CLEANUP_AUTHORIZATION_INVALID,
                    "terminal cleanup authorization is invalid or expired"
                );
            }
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_terminal_cleanup_authorizations
                SET state = CASE
                        WHEN :result = 'FAILED' THEN 'FAILED'
                        ELSE 'ACKNOWLEDGED'
                    END,
                    acknowledged_at = :receivedAt,
                    row_version = row_version + 1
                WHERE authorization_handle = :authorizationHandle
                  AND cleanup_credential_hash = :cleanupCredentialHash
                  AND state = 'ISSUED'
                  AND expires_at > :receivedAt
                """, terminalCleanupAckParameters(command));
            if (updated != 1) {
                throw new IllegalStateException(
                    "terminal cleanup authorization state was not consumed"
                );
            }
            return loadTerminalCleanupAcknowledgementByReplay(command)
                .orElseThrow(() -> new IllegalStateException(
                    "terminal cleanup acknowledgement was not persisted"
                ));
        }

        @Override
        public Optional<TerminalCleanupAckRecord>
            loadTerminalCleanupAcknowledgement(
                long bindingId,
                TerminalCleanupAckCommand command
            ) {
            return loadTerminalCleanupAcknowledgementByReplay(command).filter(
                record -> record.bindingId() == bindingId
            );
        }

        private Optional<TerminalCleanupAckRecord>
            loadTerminalCleanupAcknowledgementByReplay(
                TerminalCleanupAckCommand command
            ) {
            List<TerminalCleanupAckRecord> rows = jdbc.query("""
                SELECT acknowledgement.binding_id, binding.attempt_handle,
                       node.node_handle, binding.attempt_lease_epoch,
                       binding.fencing_token_digest,
                       authorization.authorization_handle,
                       acknowledgement.receipt_handle,
                       acknowledgement.result
                FROM visualization_bim_worker_terminal_cleanup_acknowledgements
                    acknowledgement
                JOIN visualization_bim_worker_terminal_cleanup_authorizations
                    authorization
                  ON authorization.id = acknowledgement.authorization_id
                 AND authorization.binding_id = acknowledgement.binding_id
                 AND authorization.job_id = acknowledgement.job_id
                 AND authorization.attempt_id = acknowledgement.attempt_id
                 AND authorization.project_id = acknowledgement.project_id
                 AND authorization.node_id = acknowledgement.node_id
                JOIN visualization_bim_worker_attempt_bindings binding
                  ON binding.id = acknowledgement.binding_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                WHERE acknowledgement.request_replay_id = :replayId
                  AND acknowledgement.receipt_handle = :receiptHandle
                  AND authorization.authorization_handle =
                      :authorizationHandle
                  AND authorization.cleanup_credential_hash =
                      :cleanupCredentialHash
                  AND node.node_handle = :nodeHandle
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND acknowledgement.result = :result
                  AND acknowledgement.evidence_digest = :evidenceDigest
                """, terminalCleanupAckParameters(command),
                (row, ignored) -> new TerminalCleanupAckRecord(
                    row.getLong("binding_id"),
                    new BimWorkerProtocolV1.WorkerBinding(
                        row.getString("node_handle"),
                        row.getString("attempt_handle"),
                        row.getLong("attempt_lease_epoch"),
                        row.getString("fencing_token_digest")
                    ),
                    row.getString("authorization_handle"),
                    row.getString("receipt_handle"),
                    BimWorkerControlContracts.AttemptCleanupResult.valueOf(
                        row.getString("result")
                    )
                ));
            return rows.size() == 1
                ? Optional.of(rows.getFirst())
                : Optional.empty();
        }

        private static MapSqlParameterSource
            terminalCleanupAuthorizationParameters(
                TerminalCleanupAuthorizationCommand command
            ) {
            return bindingParameters(command.binding())
                .addValue("replayId", command.replayId())
                .addValue(
                    "attemptCredentialHash",
                    command.attemptCredentialHash()
                )
                .addValue("authorizationHandle", command.authorizationHandle())
                .addValue(
                    "cleanupCredentialHash",
                    command.cleanupCredentialHash()
                )
                .addValue("issuedAt", command.issuedAt())
                .addValue("expiresAt", command.expiresAt());
        }

        private static MapSqlParameterSource terminalCleanupAckParameters(
            TerminalCleanupAckCommand command
        ) {
            return bindingParameters(command.binding())
                .addValue("replayId", command.replayId())
                .addValue("authorizationHandle", command.authorizationHandle())
                .addValue(
                    "cleanupCredentialHash",
                    command.cleanupCredentialHash()
                )
                .addValue("receiptHandle", command.receiptHandle())
                .addValue("result", command.result().name())
                .addValue("failureCode", command.failureCode())
                .addValue("failureSummary", command.failureSummary())
                .addValue("evidenceDigest", command.evidenceDigest())
                .addValue("completedAt", command.completedAt())
                .addValue("receivedAt", command.receivedAt());
        }

        @Override
        public Optional<RecoveryRecord> rotateRecoveryCredential(
            String nodeId,
            BimWorkerControlContracts.RecoveryCandidate candidate,
            String credentialHash,
            Instant receivedAt,
            Instant recoveryNotBefore,
            Instant recoveryLeaseExpiresAt
        ) {
            List<RecoveryRow> rows = jdbc.query("""
                SELECT binding.id, binding.row_version, binding.state,
                       binding.credential_hash,
                       attempt.attempt_no, attempt.status, attempt.started_at,
                       binding.lease_expires_at
                FROM visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                JOIN visualization_bim_lw_jobs job
                  ON job.id = attempt.job_id
                WHERE node.node_handle = :nodeHandle
                  AND node.status IN ('ACTIVE', 'PAUSED')
                  AND binding.attempt_handle = :attemptHandle
                  AND binding.attempt_lease_epoch = :leaseEpoch
                  AND binding.fencing_token_digest = :fenceDigest
                  AND (
                    (
                      job.status = 'READY'
                      AND attempt.status = 'SUCCEEDED'
                      AND attempt.lease_epoch >= binding.attempt_lease_epoch
                    )
                    OR (
                      (
                        attempt.lease_epoch = binding.attempt_lease_epoch
                        OR (
                          attempt.status = 'RETRYABLE_FAILED'
                          AND attempt.failure_code = 'LEASE_EXPIRED'
                          AND attempt.lease_epoch =
                              binding.attempt_lease_epoch + 1
                        )
                      )
                      AND SHA2(attempt.fencing_token, 256) =
                          binding.fencing_token_digest
                    )
                  )
                  AND (
                    (
                      job.status = 'RUNNING'
                      AND attempt.lease_expires_at = binding.lease_expires_at
                    )
                    OR (
                      job.status = 'READY'
                      AND attempt.status = 'SUCCEEDED'
                    )
                    OR attempt.status IN (
                      'RETRYABLE_FAILED',
                      'FINAL_FAILED',
                      'CANCELED'
                    )
                  )
                """, bindingParameters(candidate.binding()),
                JdbcControlStore::recoveryRow);
            if (rows.size() != 1) return Optional.empty();
            RecoveryRow row = rows.getFirst();
            BimWorkerControlContracts.ServerAttemptStatus terminal =
                terminalStatus(row.attemptStatus());
            if (terminal != null) {
                if (isTerminalAttemptCleanupStatus(terminal)
                    && !row.credentialHash().equals(credentialHash)) {
                    int updated = jdbc.update("""
                        UPDATE visualization_bim_worker_attempt_bindings binding
                        JOIN visualization_bim_lw_attempts attempt
                          ON attempt.id = binding.attempt_id
                         AND attempt.job_id = binding.job_id
                        SET binding.credential_hash = :credentialHash,
                            binding.row_version = binding.row_version + 1
                        WHERE binding.id = :bindingId
                          AND binding.row_version = :rowVersion
                          AND attempt.status = :terminalStatus
                          AND (
                            attempt.lease_epoch = binding.attempt_lease_epoch
                            OR (
                              attempt.status = 'RETRYABLE_FAILED'
                              AND attempt.failure_code = 'LEASE_EXPIRED'
                              AND attempt.lease_epoch =
                                  binding.attempt_lease_epoch + 1
                            )
                          )
                          AND SHA2(attempt.fencing_token, 256) =
                              binding.fencing_token_digest
                        """, new MapSqlParameterSource()
                        .addValue("credentialHash", credentialHash)
                        .addValue("bindingId", row.bindingId())
                        .addValue("rowVersion", row.rowVersion())
                        .addValue("terminalStatus", terminal.name()));
                    if (updated != 1) return Optional.empty();
                }
                return Optional.of(new RecoveryRecord(
                    row.attemptNumber(),
                    row.startedAt(),
                    terminal
                ));
            }
            if (!"ACTIVE".equals(row.bindingState())
                || !List.of("RUNNING", "VALIDATING", "PUBLISHING").contains(
                    row.attemptStatus()
                )
                || !row.leaseExpiresAt().isAfter(recoveryNotBefore)) {
                return Optional.empty();
            }
            boolean leaseExpired = !row.leaseExpiresAt().isAfter(receivedAt);
            if (!leaseExpired && row.credentialHash().equals(credentialHash)) {
                return Optional.of(new RecoveryRecord(
                    row.attemptNumber(),
                    row.startedAt(),
                    null
                ));
            }
            int updated = jdbc.update("""
                UPDATE visualization_bim_worker_attempt_bindings binding
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.id = binding.attempt_id
                 AND attempt.job_id = binding.job_id
                JOIN visualization_bim_lw_jobs job
                  ON job.id = attempt.job_id
                JOIN visualization_bim_worker_nodes node
                  ON node.id = binding.node_id
                SET binding.credential_hash = :credentialHash,
                    binding.lease_expires_at = CASE
                        WHEN binding.lease_expires_at <= :receivedAt
                        THEN :recoveryLeaseExpiresAt
                        ELSE binding.lease_expires_at
                    END,
                    attempt.lease_expires_at = CASE
                        WHEN attempt.lease_expires_at <= :receivedAt
                        THEN :recoveryLeaseExpiresAt
                        ELSE attempt.lease_expires_at
                    END,
                    binding.row_version = binding.row_version + 1
                WHERE binding.id = :bindingId
                  AND binding.row_version = :rowVersion
                  AND binding.state = 'ACTIVE'
                  AND binding.lease_expires_at = :previousLeaseExpiresAt
                  AND binding.lease_expires_at > :recoveryNotBefore
                  AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND attempt.lease_epoch = binding.attempt_lease_epoch
                  AND attempt.lease_owner = binding.lease_owner
                  AND attempt.lease_expires_at = binding.lease_expires_at
                  AND SHA2(attempt.fencing_token, 256) =
                      binding.fencing_token_digest
                  AND job.status = 'RUNNING'
                  AND node.node_handle = :nodeHandle
                  AND node.status IN ('ACTIVE', 'PAUSED')
                """, new MapSqlParameterSource()
                .addValue("credentialHash", credentialHash)
                .addValue("bindingId", row.bindingId())
                .addValue("rowVersion", row.rowVersion())
                .addValue("receivedAt", receivedAt)
                .addValue("recoveryNotBefore", recoveryNotBefore)
                .addValue("recoveryLeaseExpiresAt", recoveryLeaseExpiresAt)
                .addValue("previousLeaseExpiresAt", row.leaseExpiresAt())
                .addValue("nodeHandle", nodeId));
            return isExactRecoveryRotationUpdateCount(updated)
                ? Optional.of(new RecoveryRecord(
                    row.attemptNumber(),
                    row.startedAt(),
                    null
                ))
                : Optional.empty();
        }

        private static RecoveryRow recoveryRow(ResultSet row, int ignored)
            throws SQLException {
            return new RecoveryRow(
                row.getLong("id"),
                row.getLong("row_version"),
                row.getString("state"),
                row.getString("credential_hash"),
                row.getInt("attempt_no"),
                row.getString("status"),
                instant(row, "started_at"),
                instant(row, "lease_expires_at")
            );
        }

        private static BimWorkerControlContracts.ServerAttemptStatus
            terminalStatus(String status) {
            try {
                BimWorkerControlContracts.ServerAttemptStatus parsed =
                    BimWorkerControlContracts.ServerAttemptStatus.valueOf(status);
                return parsed.terminal() ? parsed : null;
            } catch (IllegalArgumentException unsupported) {
                return null;
            }
        }

        private static MapSqlParameterSource bindingParameters(
            BindingCommand command
        ) {
            return new MapSqlParameterSource()
                .addValue("jobId", command.jobId())
                .addValue("attemptId", command.attemptId())
                .addValue("nodePk", command.nodePk())
                .addValue("nodeHandle", command.nodeHandle())
                .addValue("attemptHandle", command.attemptHandle())
                .addValue("credentialHash", command.credentialHash())
                .addValue("fenceDigest", command.fenceDigest())
                .addValue("leaseEpoch", command.leaseEpoch())
                .addValue("leaseOwner", command.leaseOwner());
        }

        private static MapSqlParameterSource bindingParameters(
            BimWorkerProtocolV1.WorkerBinding binding
        ) {
            return new MapSqlParameterSource()
                .addValue("nodeHandle", binding.nodeId())
                .addValue("attemptHandle", binding.attemptHandle())
                .addValue("leaseEpoch", binding.leaseEpoch())
                .addValue("fenceDigest", binding.fencingTokenDigest());
        }

        private static String normalizedReason(String reason) {
            String safe = reason == null ? "REMOTE_ATTEMPT_CLOSED" : reason;
            safe = safe.trim().toUpperCase().replaceAll("[^A-Z0-9_]", "_");
            return safe.substring(0, Math.min(safe.length(), 96));
        }

        private static Instant instant(ResultSet row, String column)
            throws SQLException {
            if (row.getTimestamp(column) == null) {
                throw new IllegalStateException(
                    "worker ledger timestamp is unavailable"
                );
            }
            return row.getTimestamp(column).toInstant();
        }

        private static Long nullableLong(ResultSet row, String column)
            throws SQLException {
            long value = row.getLong(column);
            return row.wasNull() ? null : value;
        }

        private static Integer nullableInteger(ResultSet row, String column)
            throws SQLException {
            int value = row.getInt(column);
            return row.wasNull() ? null : value;
        }

        private static Instant nullableInstant(ResultSet row, String column)
            throws SQLException {
            java.sql.Timestamp value = row.getTimestamp(column);
            return value == null ? null : value.toInstant();
        }

        private static BimWorkerAttemptProgressPolicy.Progress progress(
            ResultSet row
        ) throws SQLException {
            String phase = row.getString("detail_phase");
            if (phase == null) return null;
            return new BimWorkerAttemptProgressPolicy.Progress(
                BimWorkerControlContracts.AttemptDetailPhase.valueOf(phase),
                nullableInteger(row, "progress_basis_points"),
                nullableLong(row, "progress_completed_units"),
                nullableLong(row, "progress_total_units"),
                nullableLong(row, "progress_loaded_bytes"),
                nullableLong(row, "progress_total_bytes"),
                nullableInstant(row, "progress_observed_at")
            );
        }

        private record RequestReplayRow(
            long replayId,
            long nodePk,
            String nodeHandle,
            String operation,
            String requestDigest,
            String outcome,
            Long responseBindingId
        ) { }

        private record RecoveryRow(
            long bindingId,
            long rowVersion,
            String bindingState,
            String credentialHash,
            int attemptNumber,
            String attemptStatus,
            Instant startedAt,
            Instant leaseExpiresAt
        ) { }

        private record AttemptProgressRow(
            long attemptId,
            long jobId,
            long rowVersion,
            BimWorkerAttemptProgressPolicy.Progress progress
        ) { }
    }
}
