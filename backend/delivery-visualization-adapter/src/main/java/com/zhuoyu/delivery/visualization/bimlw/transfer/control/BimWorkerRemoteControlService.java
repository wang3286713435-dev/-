package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.List;

/** Node-facing control service behind the mTLS-only HTTP adapter. */
public final class BimWorkerRemoteControlService {

    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
    private static final Duration NO_WORK_RETRY = Duration.ofSeconds(10);

    private final BimWorkerRemoteControlLedgerPort ledger;
    private final Clock clock;

    public BimWorkerRemoteControlService(
        BimWorkerRemoteControlLedgerPort ledger,
        Clock clock
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public BimWorkerControlContracts.NodeRegistrationResponse register(
        BimWorkerControlContracts.NodeRegistrationRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.NodeRegistrationRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(
            authenticatedNodeId,
            safe.report().nodeId()
        );
        BimWorkerRemoteControlLedgerPort.RegistrationResult result =
            ledger.register(safe);
        Instant now = clock.instant();
        Instant nextHeartbeat = result.decision()
            == BimWorkerControlContracts.RegistrationDecision.ACCEPTED
            ? now.plus(HEARTBEAT_INTERVAL)
            : null;
        return new BimWorkerControlContracts.NodeRegistrationResponse(
            responseMetadata(safe.metadata(), now),
            authenticatedNodeId,
            result.decision(),
            nextHeartbeat,
            now
        );
    }

    public BimWorkerControlContracts.NodeHeartbeatResponse heartbeat(
        BimWorkerControlContracts.NodeHeartbeatRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.NodeHeartbeatRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.nodeId());
        BimWorkerRemoteControlLedgerPort.HeartbeatResult result =
            ledger.heartbeat(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts.NodeHeartbeatResponse(
            responseMetadata(safe.metadata(), now),
            authenticatedNodeId,
            result.directive(),
            now.plus(HEARTBEAT_INTERVAL),
            now
        );
    }

    public BimWorkerControlContracts.NodeDrainResponse drain(
        BimWorkerControlContracts.NodeDrainRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.NodeDrainRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.nodeId());
        BimWorkerRemoteControlLedgerPort.DrainResult result =
            ledger.drain(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts.NodeDrainResponse(
            responseMetadata(safe.metadata(), now),
            authenticatedNodeId,
            result.accepted(),
            now
        );
    }

    public BimWorkerControlContracts.AttemptClaimResponse claim(
        BimWorkerControlContracts.AttemptClaimRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.AttemptClaimRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.nodeId());
        BimWorkerRemoteControlLedgerPort.ClaimResult result =
            ledger.claimResult(safe, authenticatedNodeId);
        Instant now = clock.instant();
        if (result.disposition()
            != BimWorkerControlContracts.ClaimDisposition.CLAIMED) {
            return new BimWorkerControlContracts.AttemptClaimResponse(
                responseMetadata(safe.metadata(), now),
                result.disposition(),
                null,
                null,
                now.plus(NO_WORK_RETRY)
            );
        }
        BimWorkerRemoteControlLedgerPort.ClaimedWork work = result.work();
        return new BimWorkerControlContracts.AttemptClaimResponse(
            responseMetadata(safe.metadata(), now),
            BimWorkerControlContracts.ClaimDisposition.CLAIMED,
            work.attempt(),
            work.execution(),
            null
        );
    }

    public BimWorkerControlContracts.AttemptLeaseRenewResponse renewLease(
        BimWorkerControlContracts.AttemptLeaseRenewRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.AttemptLeaseRenewRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(
            authenticatedNodeId,
            safe.binding().nodeId()
        );
        BimWorkerRemoteControlLedgerPort.LeaseResult result =
            ledger.renewLease(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts.AttemptLeaseRenewResponse(
            responseMetadata(safe.metadata(), now),
            result.directive(),
            result.binding(),
            result.leaseExpiresAt(),
            result.cancellationReason()
        );
    }

    public BimWorkerControlContracts.AttemptFinalResponse finalStatus(
        BimWorkerControlContracts.AttemptFinalReport report,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.AttemptFinalReport safe =
            Objects.requireNonNull(report, "report");
        requireNodeIdentity(
            authenticatedNodeId,
            safe.binding().nodeId()
        );
        BimWorkerRemoteControlLedgerPort.FinalResult result =
            ledger.finalStatus(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts.AttemptFinalResponse(
            responseMetadata(safe.metadata(), now),
            safe.binding().attemptHandle(),
            result.status(),
            result.accepted(),
            now
        );
    }

    public BimWorkerControlContracts.AttemptCancelAcknowledgementResponse
        acknowledgeCancellation(
            BimWorkerControlContracts.AttemptCancelAcknowledgement request,
            String authenticatedNodeId
        ) {
        BimWorkerControlContracts.AttemptCancelAcknowledgement safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.binding().nodeId());
        BimWorkerRemoteControlLedgerPort.CancelAckResult result =
            ledger.acknowledgeCancellation(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts
            .AttemptCancelAcknowledgementResponse(
                responseMetadata(safe.metadata(), now),
                result.binding(),
                result.receiptHandle(),
                result.status(),
                result.accepted(),
                now
            );
    }

    public BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationResponse
        authorizeTerminalCleanup(
            BimWorkerControlContracts
                .AttemptTerminalCleanupAuthorizationRequest request,
            String authenticatedNodeId
        ) {
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            safe = Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.binding().nodeId());
        BimWorkerRemoteControlLedgerPort.TerminalCleanupAuthorizationResult
            result = ledger.authorizeTerminalCleanup(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationResponse(
                responseMetadata(safe.metadata(), now),
                result.binding(),
                result.authorizationHandle(),
                result.cleanupCredential(),
                result.terminalStatus(),
                result.issuedAt(),
                result.expiresAt()
            );
    }

    public BimWorkerControlContracts
        .AttemptTerminalCleanupAcknowledgementResponse
        acknowledgeTerminalCleanup(
            BimWorkerControlContracts
                .AttemptTerminalCleanupAcknowledgement request,
            String authenticatedNodeId
        ) {
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.binding().nodeId());
        BimWorkerRemoteControlLedgerPort.TerminalCleanupAckResult result =
            ledger.acknowledgeTerminalCleanup(safe);
        Instant now = clock.instant();
        return new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgementResponse(
                responseMetadata(safe.metadata(), now),
                result.binding(),
                result.authorizationHandle(),
                result.receiptHandle(),
                result.result(),
                result.accepted(),
                now
            );
    }

    public BimWorkerControlContracts.AttemptRecoveryResponse recover(
        BimWorkerControlContracts.AttemptRecoveryRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerControlContracts.AttemptRecoveryRequest safe =
            Objects.requireNonNull(request, "request");
        requireNodeIdentity(authenticatedNodeId, safe.nodeId());
        List<BimWorkerControlContracts.RecoveryDecision> decisions =
            List.copyOf(ledger.recover(safe));
        Instant now = clock.instant();
        return new BimWorkerControlContracts.AttemptRecoveryResponse(
            responseMetadata(safe.metadata(), now),
            authenticatedNodeId,
            decisions,
            now
        );
    }

    private static void requireNodeIdentity(
        String authenticatedNodeId,
        String requestNodeId
    ) {
        if (!Objects.equals(authenticatedNodeId, requestNodeId)) {
            throw new BimWorkerRemoteControlException(
                BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
                "worker device identity does not match the request"
            );
        }
    }

    private static BimWorkerProtocolV1.Metadata responseMetadata(
        BimWorkerProtocolV1.Metadata request,
        Instant now
    ) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            request.requestId(),
            now
        );
    }
}
