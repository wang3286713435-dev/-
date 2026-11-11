package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import java.util.Objects;
import java.util.Optional;
import java.time.Instant;
import java.util.List;

/** Authoritative node and attempt ledger used by the remote control plane. */
public interface BimWorkerRemoteControlLedgerPort {

    RegistrationResult register(
        BimWorkerControlContracts.NodeRegistrationRequest request
    );

    HeartbeatResult heartbeat(
        BimWorkerControlContracts.NodeHeartbeatRequest request
    );

    DrainResult drain(BimWorkerControlContracts.NodeDrainRequest request);

    default ClaimResult claimResult(
        BimWorkerControlContracts.AttemptClaimRequest request
    ) {
        Optional<ClaimedWork> claimed = claim(request);
        return claimed.map(ClaimResult::claimed).orElseGet(
            ClaimResult::noWork
        );
    }

    default ClaimResult claimResult(
        BimWorkerControlContracts.AttemptClaimRequest request,
        String authenticatedNodeHandle
    ) {
        if (!Objects.equals(authenticatedNodeHandle, request.nodeId())) {
            throw new SecurityException("authenticated worker node does not match");
        }
        return claimResult(request);
    }

    Optional<ClaimedWork> claim(
        BimWorkerControlContracts.AttemptClaimRequest request
    );

    LeaseResult renewLease(
        BimWorkerControlContracts.AttemptLeaseRenewRequest request
    );

    FinalResult finalStatus(
        BimWorkerControlContracts.AttemptFinalReport report
    );

    CancelAckResult acknowledgeCancellation(
        BimWorkerControlContracts.AttemptCancelAcknowledgement request
    );

    default TerminalCleanupAuthorizationResult authorizeTerminalCleanup(
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            request
    ) {
        throw new UnsupportedOperationException(
            "terminal cleanup authorization is unavailable"
        );
    }

    default TerminalCleanupAckResult acknowledgeTerminalCleanup(
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement request
    ) {
        throw new UnsupportedOperationException(
            "terminal cleanup acknowledgement is unavailable"
        );
    }

    List<BimWorkerControlContracts.RecoveryDecision> recover(
        BimWorkerControlContracts.AttemptRecoveryRequest request
    );

    record RegistrationResult(
        BimWorkerControlContracts.RegistrationDecision decision
    ) {
        public RegistrationResult {
            decision = Objects.requireNonNull(decision, "decision");
        }
    }

    record HeartbeatResult(
        BimWorkerControlContracts.HeartbeatDirective directive
    ) {
        public HeartbeatResult {
            directive = Objects.requireNonNull(directive, "directive");
        }
    }

    record DrainResult(boolean accepted) { }

    record ClaimResult(
        BimWorkerControlContracts.ClaimDisposition disposition,
        ClaimedWork work
    ) {
        public ClaimResult {
            disposition = Objects.requireNonNull(disposition, "disposition");
            if ((disposition
                == BimWorkerControlContracts.ClaimDisposition.CLAIMED)
                != (work != null)) {
                throw new IllegalArgumentException(
                    "only CLAIMED can carry remote work"
                );
            }
        }

        public static ClaimResult claimed(ClaimedWork work) {
            return new ClaimResult(
                BimWorkerControlContracts.ClaimDisposition.CLAIMED,
                Objects.requireNonNull(work, "work")
            );
        }

        public static ClaimResult noWork() {
            return new ClaimResult(
                BimWorkerControlContracts.ClaimDisposition.NO_WORK,
                null
            );
        }

        public static ClaimResult drained() {
            return new ClaimResult(
                BimWorkerControlContracts.ClaimDisposition.DRAINED,
                null
            );
        }
    }

    record ClaimedWork(
        BimWorkerAttemptContracts.ClaimedAttempt attempt,
        BimWorkerControlContracts.AttemptExecutionDescriptor execution
    ) {
        public ClaimedWork {
            attempt = Objects.requireNonNull(attempt, "attempt");
            execution = Objects.requireNonNull(execution, "execution");
        }
    }

    record LeaseResult(
        BimWorkerControlContracts.LeaseDirective directive,
        com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1
            .WorkerBinding binding,
        Instant leaseExpiresAt,
        BimWorkerControlContracts.CancellationReason cancellationReason
    ) {
        public LeaseResult {
            directive = Objects.requireNonNull(directive, "directive");
            binding = Objects.requireNonNull(binding, "binding");
            leaseExpiresAt = Objects.requireNonNull(
                leaseExpiresAt,
                "leaseExpiresAt"
            );
            if ((directive == BimWorkerControlContracts.LeaseDirective.CANCEL)
                != (cancellationReason != null)) {
                throw new IllegalArgumentException(
                    "only a canceled lease requires a cancellation reason"
                );
            }
        }
    }

    record FinalResult(
        BimWorkerControlContracts.ServerAttemptStatus status,
        boolean accepted
    ) {
        public FinalResult {
            status = Objects.requireNonNull(status, "status");
            if (!status.terminal()) {
                throw new IllegalArgumentException(
                    "a final result must contain a terminal status"
                );
            }
        }
    }

    record CancelAckResult(
        com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1
            .WorkerBinding binding,
        String receiptHandle,
        BimWorkerControlContracts.ServerAttemptStatus status,
        boolean accepted
    ) {
        public CancelAckResult {
            binding = Objects.requireNonNull(binding, "binding");
            receiptHandle = Objects.requireNonNull(
                receiptHandle,
                "receiptHandle"
            );
            status = Objects.requireNonNull(status, "status");
            if (status != BimWorkerControlContracts.ServerAttemptStatus.CANCELED) {
                throw new IllegalArgumentException(
                    "cancel acknowledgement must report CANCELED"
                );
            }
        }
    }

    record TerminalCleanupAuthorizationResult(
        com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1
            .WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredential,
        BimWorkerControlContracts.ServerAttemptStatus terminalStatus,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public TerminalCleanupAuthorizationResult {
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = Objects.requireNonNull(
                authorizationHandle,
                "authorizationHandle"
            );
            cleanupCredential = Objects.requireNonNull(
                cleanupCredential,
                "cleanupCredential"
            );
            terminalStatus = Objects.requireNonNull(
                terminalStatus,
                "terminalStatus"
            );
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    record TerminalCleanupAckResult(
        com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1
            .WorkerBinding binding,
        String authorizationHandle,
        String receiptHandle,
        BimWorkerControlContracts.AttemptCleanupResult result,
        boolean accepted
    ) {
        public TerminalCleanupAckResult {
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = Objects.requireNonNull(
                authorizationHandle,
                "authorizationHandle"
            );
            receiptHandle = Objects.requireNonNull(
                receiptHandle,
                "receiptHandle"
            );
            result = Objects.requireNonNull(result, "result");
        }
    }
}
