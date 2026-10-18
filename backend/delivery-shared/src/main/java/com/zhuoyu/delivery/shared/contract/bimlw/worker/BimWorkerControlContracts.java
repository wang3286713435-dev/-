package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Version-one node and attempt control-plane payloads. */
public final class BimWorkerControlContracts {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PROVIDER_ID = Pattern.compile(
        "[A-Z][A-Z0-9_]{0,63}"
    );
    private static final Pattern FAILURE_CODE = Pattern.compile(
        "[A-Z][A-Z0-9_]{0,95}"
    );

    private BimWorkerControlContracts() {
    }

    public enum NodeRuntimeState {
        ACTIVE,
        DRAINING
    }

    public enum LocalAttemptPhase {
        CLAIMED,
        DOWNLOADING,
        CONVERTING,
        UPLOADING,
        AWAITING_PUBLICATION,
        CLEANING
    }

    public enum AttemptDetailPhase {
        PREPARING,
        DOWNLOADING,
        IFCOPENSHELL,
        FRAGMENTS,
        VALIDATING,
        UPLOADING,
        PUBLISHING
    }

    public enum DrainMode {
        GRACEFUL,
        EMERGENCY
    }

    public enum DrainReason {
        OPERATOR_REQUEST,
        LOW_WORK_DISK,
        LOW_MEMORY,
        CERTIFICATE_ROTATION,
        SOFTWARE_UPDATE,
        HEALTH_CHECK_FAILED
    }

    public enum ClaimDisposition {
        CLAIMED,
        NO_WORK,
        DRAINED
    }

    public enum LeaseDirective {
        CONTINUE,
        CANCEL,
        DRAIN_AFTER_ATTEMPT
    }

    public enum CancellationReason {
        OPERATOR_CANCELED,
        SOURCE_SUPERSEDED,
        SOURCE_BINDING_CHANGED,
        PROJECT_ACCESS_REVOKED,
        NODE_CERTIFICATE_REVOKED,
        LEASE_LOST
    }

    public enum ServerAttemptStatus {
        QUEUED,
        RUNNING,
        VALIDATING,
        PUBLISHING,
        SUCCEEDED,
        RETRYABLE_FAILED,
        FINAL_FAILED,
        OUTCOME_UNKNOWN,
        CANCELED,
        SUPERSEDED;

        public boolean terminal() {
            return ordinal() >= SUCCEEDED.ordinal();
        }
    }

    public enum RecoveryAction {
        RESUME,
        STOP_AND_QUARANTINE,
        REQUEST_CLEANUP_AUTHORIZATION
    }

    public enum AttemptCleanupResult {
        DELETED,
        ALREADY_ABSENT,
        FAILED
    }

    public enum RegistrationDecision {
        ACCEPTED,
        ROTATE_CERTIFICATE,
        UPGRADE_AGENT,
        REJECTED
    }

    public enum HeartbeatDirective {
        CONTINUE,
        DRAIN,
        ROTATE_CERTIFICATE,
        UPGRADE_AGENT
    }

    public record NodeRegistrationRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerNodeContracts.CapabilityReport report
    ) {
        public NodeRegistrationRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            report = Objects.requireNonNull(report, "report");
        }
    }

    public record ActiveAttemptHeartbeat(
        BimWorkerProtocolV1.WorkerBinding binding,
        LocalAttemptPhase phase,
        Integer progressBasisPoints,
        Instant observedAt,
        AttemptDetailPhase detailPhase,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes
    ) {
        public ActiveAttemptHeartbeat(
            BimWorkerProtocolV1.WorkerBinding binding,
            LocalAttemptPhase phase,
            int progressBasisPoints,
            Instant observedAt
        ) {
            this(
                binding, phase, progressBasisPoints, observedAt,
                null, null, null, null, null
            );
        }

        public ActiveAttemptHeartbeat {
            binding = Objects.requireNonNull(binding, "binding");
            phase = Objects.requireNonNull(phase, "phase");
            validateProgress(
                progressBasisPoints, observedAt, detailPhase,
                completedUnits, totalUnits, loadedBytes, totalBytes
            );
        }
    }

    public record NodeHeartbeatRequest(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        NodeRuntimeState state,
        List<ActiveAttemptHeartbeat> attempts,
        BimWorkerNodeContracts.ResourceCapacity resources
    ) {
        public NodeHeartbeatRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            state = Objects.requireNonNull(state, "state");
            attempts = List.copyOf(Objects.requireNonNull(
                attempts,
                "attempts"
            ));
            HashSet<String> attemptHandles = new HashSet<>();
            for (ActiveAttemptHeartbeat attempt : attempts) {
                if (!nodeId.equals(attempt.binding().nodeId())) {
                    throw new IllegalArgumentException(
                        "heartbeat attempt must belong to the reporting node"
                    );
                }
                if (!attemptHandles.add(attempt.binding().attemptHandle())) {
                    throw new IllegalArgumentException(
                        "heartbeat cannot repeat an attemptHandle"
                    );
                }
            }
            resources = Objects.requireNonNull(resources, "resources");
        }
    }

    public record NodeDrainRequest(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        DrainMode mode,
        DrainReason reason
    ) {
        public NodeDrainRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            mode = Objects.requireNonNull(mode, "mode");
            reason = Objects.requireNonNull(reason, "reason");
        }
    }

    public record ArtifactPackagePlan(
        String packageSchemaVersion,
        List<BimArtifactPayloadSlot> requiredSlots,
        String planDigest
    ) {
        public ArtifactPackagePlan {
            if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
                packageSchemaVersion
            )) {
                throw new IllegalArgumentException(
                    "packageSchemaVersion must be the exact-source schema"
                );
            }
            requiredSlots = List.copyOf(Objects.requireNonNull(
                requiredSlots,
                "requiredSlots"
            ));
            if (!requiredSlots.equals(
                BimArtifactPayloadSlot.requiredSlots()
            )) {
                throw new IllegalArgumentException(
                    "requiredSlots must contain the canonical eight slots"
                );
            }
            planDigest = requireDigest(planDigest, "planDigest");
        }
    }

    public record AttemptExecutionDescriptor(
        int attemptNumber,
        BimProfile desiredProfile,
        String providerId,
        String configDigest,
        ArtifactPackagePlan packagePlan
    ) {
        public AttemptExecutionDescriptor {
            if (attemptNumber <= 0) {
                throw new IllegalArgumentException(
                    "attemptNumber must be positive"
                );
            }
            desiredProfile = Objects.requireNonNull(
                desiredProfile,
                "desiredProfile"
            );
            if (providerId == null
                || !PROVIDER_ID.matcher(providerId).matches()) {
                throw new IllegalArgumentException(
                    "providerId must be a stable uppercase identifier"
                );
            }
            configDigest = requireDigest(configDigest, "configDigest");
            packagePlan = Objects.requireNonNull(packagePlan, "packagePlan");
        }
    }

    public record AttemptClaimResponse(
        BimWorkerProtocolV1.Metadata metadata,
        ClaimDisposition disposition,
        BimWorkerAttemptContracts.ClaimedAttempt claimedAttempt,
        AttemptExecutionDescriptor execution,
        Instant retryAfter
    ) {
        public AttemptClaimResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            disposition = Objects.requireNonNull(disposition, "disposition");
            boolean hasClaim = claimedAttempt != null || execution != null;
            if (disposition == ClaimDisposition.CLAIMED) {
                if (claimedAttempt == null || execution == null) {
                    throw new IllegalArgumentException(
                        "CLAIMED requires an attempt and execution descriptor"
                    );
                }
                if (retryAfter != null) {
                    throw new IllegalArgumentException(
                        "CLAIMED cannot carry retryAfter"
                    );
                }
            } else {
                if (hasClaim) {
                    throw new IllegalArgumentException(
                        "a non-claim response cannot carry attempt data"
                    );
                }
                if (retryAfter == null
                    || !retryAfter.isAfter(metadata.sentAt())) {
                    throw new IllegalArgumentException(
                        "a non-claim response requires a future retryAfter"
                    );
                }
            }
        }
    }

    public record AttemptClaimRequest(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        String agentBuildDigest,
        List<BimWorkerNodeContracts.NodeCapability> capabilities,
        int availableRvtSlots,
        int availableIfcSlots
    ) {
        public AttemptClaimRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            agentBuildDigest = requireDigest(
                agentBuildDigest,
                "agentBuildDigest"
            );
            capabilities = List.copyOf(Objects.requireNonNull(
                capabilities,
                "capabilities"
            ));
            List<BimWorkerNodeContracts.NodeCapability> canonical =
                capabilities.stream().distinct().sorted().toList();
            if (capabilities.isEmpty() || !capabilities.equals(canonical)) {
                throw new IllegalArgumentException(
                    "capabilities must be unique and in canonical order"
                );
            }
            if (availableRvtSlots < 0 || availableIfcSlots < 0) {
                throw new IllegalArgumentException(
                    "available conversion slots must be non-negative"
                );
            }
            if (capabilities.contains(
                BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
            ) && availableRvtSlots < 1) {
                throw new IllegalArgumentException(
                    "REVIT_BRIDGE claim requires an available RVT slot"
                );
            }
            if (capabilities.contains(
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
            ) && availableIfcSlots < 1) {
                throw new IllegalArgumentException(
                    "IFC_OPEN_SOURCE claim requires an available IFC slot"
                );
            }
        }
    }

    public record AttemptLeaseRenewRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        LocalAttemptPhase phase,
        Integer progressBasisPoints,
        Instant observedAt,
        AttemptDetailPhase detailPhase,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes
    ) {
        public AttemptLeaseRenewRequest(
            BimWorkerProtocolV1.Metadata metadata,
            BimWorkerProtocolV1.WorkerBinding binding,
            String attemptCredential,
            LocalAttemptPhase phase,
            int progressBasisPoints,
            Instant observedAt
        ) {
            this(
                metadata, binding, attemptCredential, phase,
                progressBasisPoints, observedAt,
                null, null, null, null, null
            );
        }

        public AttemptLeaseRenewRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            phase = Objects.requireNonNull(phase, "phase");
            validateProgress(
                progressBasisPoints, observedAt, detailPhase,
                completedUnits, totalUnits, loadedBytes, totalBytes
            );
        }

        @Override
        public String toString() {
            return "AttemptLeaseRenewRequest[metadata=" + metadata
                + ", binding=" + binding
                + ", attemptCredential=<redacted>, phase=" + phase
                + ", progressBasisPoints=" + progressBasisPoints
                + ", detailPhase=" + detailPhase
                + ", observedAt=" + observedAt + "]";
        }
    }

    private static void validateProgress(
        Integer progressBasisPoints,
        Instant observedAt,
        AttemptDetailPhase detailPhase,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes
    ) {
        if (progressBasisPoints != null
            && (progressBasisPoints < 0 || progressBasisPoints > 10_000)) {
            throw new IllegalArgumentException(
                "progressBasisPoints must be between zero and 10000"
            );
        }
        validateProgressPair("units", completedUnits, totalUnits);
        validateProgressPair("bytes", loadedBytes, totalBytes);
        boolean hasDetailedProgress = detailPhase != null
            || completedUnits != null || totalUnits != null
            || loadedBytes != null || totalBytes != null;
        if (hasDetailedProgress && detailPhase == null) {
            throw new IllegalArgumentException(
                "detailed progress requires detailPhase"
            );
        }
        if (detailPhase != null && observedAt == null) {
            throw new IllegalArgumentException(
                "detailed progress requires observedAt"
            );
        }
    }

    private static void validateProgressPair(
        String label,
        Long completed,
        Long total
    ) {
        if ((completed == null) != (total == null)) {
            throw new IllegalArgumentException(
                label + " progress requires completed and total values"
            );
        }
        if (completed != null
            && (completed < 0L || total <= 0L || completed > total)) {
            throw new IllegalArgumentException(label + " progress is invalid");
        }
    }

    public record AttemptLeaseRenewResponse(
        BimWorkerProtocolV1.Metadata metadata,
        LeaseDirective directive,
        BimWorkerProtocolV1.WorkerBinding binding,
        Instant leaseExpiresAt,
        CancellationReason cancellationReason
    ) {
        public AttemptLeaseRenewResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            directive = Objects.requireNonNull(directive, "directive");
            binding = Objects.requireNonNull(binding, "binding");
            leaseExpiresAt = Objects.requireNonNull(
                leaseExpiresAt,
                "leaseExpiresAt"
            );
            if (!leaseExpiresAt.isAfter(metadata.sentAt())) {
                throw new IllegalArgumentException(
                    "leaseExpiresAt must be after the response timestamp"
                );
            }
            if ((directive == LeaseDirective.CANCEL)
                != (cancellationReason != null)) {
                throw new IllegalArgumentException(
                    "only CANCEL requires a cancellationReason"
                );
            }
        }
    }

    public record AttemptFinalReport(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        ServerAttemptStatus status,
        String failureCode,
        String failureSummary,
        String evidenceDigest,
        Instant finishedAt
    ) {
        public AttemptFinalReport {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            status = Objects.requireNonNull(status, "status");
            if (!status.terminal()) {
                throw new IllegalArgumentException(
                    "a final report requires a terminal server status"
                );
            }
            if (status == ServerAttemptStatus.SUCCEEDED) {
                if (failureCode != null || failureSummary != null) {
                    throw new IllegalArgumentException(
                        "SUCCEEDED cannot carry failure details"
                    );
                }
            } else {
                if (failureCode == null
                    || !FAILURE_CODE.matcher(failureCode).matches()) {
                    throw new IllegalArgumentException(
                        "a non-success final report requires a failureCode"
                    );
                }
                failureSummary = requireSafeText(
                    failureSummary,
                    "failureSummary",
                    512
                );
            }
            evidenceDigest = requireDigest(
                evidenceDigest,
                "evidenceDigest"
            );
            finishedAt = Objects.requireNonNull(finishedAt, "finishedAt");
        }

        @Override
        public String toString() {
            return "AttemptFinalReport[metadata=" + metadata
                + ", binding=" + binding
                + ", attemptCredential=<redacted>, status=" + status
                + ", failureCode=" + failureCode
                + ", failureSummary=" + failureSummary
                + ", evidenceDigest=" + evidenceDigest
                + ", finishedAt=" + finishedAt + "]";
        }
    }

    public record AttemptCancelAcknowledgement(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        CancellationReason reason,
        LocalAttemptPhase interruptedPhase,
        Instant acknowledgedAt
    ) {
        public AttemptCancelAcknowledgement {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            reason = Objects.requireNonNull(reason, "reason");
            interruptedPhase = Objects.requireNonNull(
                interruptedPhase,
                "interruptedPhase"
            );
            acknowledgedAt = Objects.requireNonNull(
                acknowledgedAt,
                "acknowledgedAt"
            );
        }

        @Override
        public String toString() {
            return "AttemptCancelAcknowledgement[metadata=" + metadata
                + ", binding=" + binding
                + ", attemptCredential=<redacted>, reason=" + reason
                + ", interruptedPhase=" + interruptedPhase
                + ", acknowledgedAt=" + acknowledgedAt + "]";
        }
    }

    public record AttemptCancelAcknowledgementResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String receiptHandle,
        ServerAttemptStatus serverStatus,
        boolean accepted,
        Instant serverTime
    ) {
        public AttemptCancelAcknowledgementResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            receiptHandle = BimWorkerProtocolV1.requireHandle(
                receiptHandle,
                "bimcancelack_",
                "receiptHandle"
            );
            serverStatus = Objects.requireNonNull(
                serverStatus,
                "serverStatus"
            );
            if (serverStatus != ServerAttemptStatus.CANCELED) {
                throw new IllegalArgumentException(
                    "cancel acknowledgement requires CANCELED server status"
                );
            }
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    public record AttemptTerminalCleanupAuthorizationRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential
    ) {
        public AttemptTerminalCleanupAuthorizationRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
        }

        @Override
        public String toString() {
            return "AttemptTerminalCleanupAuthorizationRequest[metadata="
                + metadata + ", binding=" + binding
                + ", attemptCredential=<redacted>]";
        }
    }

    public record AttemptTerminalCleanupAuthorizationResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredential,
        ServerAttemptStatus terminalStatus,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public AttemptTerminalCleanupAuthorizationResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimattemptcleanupauth_",
                "authorizationHandle"
            );
            cleanupCredential = BimWorkerProtocolV1.requireCredential(
                cleanupCredential,
                "bimattemptcleanup_",
                "cleanupCredential"
            );
            terminalStatus = Objects.requireNonNull(
                terminalStatus,
                "terminalStatus"
            );
            if (terminalStatus != ServerAttemptStatus.RETRYABLE_FAILED
                && terminalStatus != ServerAttemptStatus.FINAL_FAILED
                && terminalStatus != ServerAttemptStatus.CANCELED) {
                throw new IllegalArgumentException(
                    "terminal cleanup requires a failed or canceled attempt"
                );
            }
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException(
                    "terminal cleanup authorization must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "AttemptTerminalCleanupAuthorizationResponse[metadata="
                + metadata + ", binding=" + binding
                + ", authorizationHandle=" + authorizationHandle
                + ", cleanupCredential=<redacted>, terminalStatus="
                + terminalStatus + ", issuedAt=" + issuedAt
                + ", expiresAt=" + expiresAt + "]";
        }
    }

    public record AttemptTerminalCleanupAcknowledgement(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredential,
        AttemptCleanupResult result,
        String failureCode,
        String failureSummary,
        String evidenceDigest,
        Instant completedAt
    ) {
        public AttemptTerminalCleanupAcknowledgement {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimattemptcleanupauth_",
                "authorizationHandle"
            );
            cleanupCredential = BimWorkerProtocolV1.requireCredential(
                cleanupCredential,
                "bimattemptcleanup_",
                "cleanupCredential"
            );
            result = Objects.requireNonNull(result, "result");
            if (result == AttemptCleanupResult.FAILED) {
                if (failureCode == null
                    || !FAILURE_CODE.matcher(failureCode).matches()) {
                    throw new IllegalArgumentException(
                        "FAILED cleanup requires a stable failureCode"
                    );
                }
                failureSummary = requireSafeText(
                    failureSummary,
                    "failureSummary",
                    512
                );
            } else if (failureCode != null || failureSummary != null) {
                throw new IllegalArgumentException(
                    "successful cleanup cannot carry failure details"
                );
            }
            evidenceDigest = requireDigest(
                evidenceDigest,
                "evidenceDigest"
            );
            completedAt = Objects.requireNonNull(completedAt, "completedAt");
        }

        @Override
        public String toString() {
            return "AttemptTerminalCleanupAcknowledgement[metadata="
                + metadata + ", binding=" + binding
                + ", authorizationHandle=" + authorizationHandle
                + ", cleanupCredential=<redacted>, result=" + result
                + ", failureCode=" + failureCode
                + ", failureSummary=" + failureSummary
                + ", evidenceDigest=" + evidenceDigest
                + ", completedAt=" + completedAt + "]";
        }
    }

    public record AttemptTerminalCleanupAcknowledgementResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String receiptHandle,
        AttemptCleanupResult result,
        boolean accepted,
        Instant serverTime
    ) {
        public AttemptTerminalCleanupAcknowledgementResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimattemptcleanupauth_",
                "authorizationHandle"
            );
            receiptHandle = BimWorkerProtocolV1.requireHandle(
                receiptHandle,
                "bimattemptcleanupack_",
                "receiptHandle"
            );
            result = Objects.requireNonNull(result, "result");
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    public record RecoveryCandidate(
        BimWorkerProtocolV1.WorkerBinding binding,
        LocalAttemptPhase localPhase,
        String localStateDigest,
        Instant observedAt
    ) {
        public RecoveryCandidate {
            binding = Objects.requireNonNull(binding, "binding");
            localPhase = Objects.requireNonNull(localPhase, "localPhase");
            localStateDigest = requireDigest(
                localStateDigest,
                "localStateDigest"
            );
            observedAt = Objects.requireNonNull(observedAt, "observedAt");
        }
    }

    public record AttemptRecoveryRequest(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        List<RecoveryCandidate> candidates
    ) {
        public AttemptRecoveryRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            candidates = List.copyOf(Objects.requireNonNull(
                candidates,
                "candidates"
            ));
            HashSet<String> handles = new HashSet<>();
            for (RecoveryCandidate candidate : candidates) {
                if (!nodeId.equals(candidate.binding().nodeId())) {
                    throw new IllegalArgumentException(
                        "recovery candidate must belong to the reporting node"
                    );
                }
                if (!handles.add(candidate.binding().attemptHandle())) {
                    throw new IllegalArgumentException(
                        "recovery request cannot repeat an attemptHandle"
                    );
                }
            }
        }
    }

    /**
     * Short-lived server authority returned after a node restart.
     *
     * <p>A successful publication reuses the publication cleanup ledger and
     * therefore carries its immutable publication identity. Failed and
     * canceled attempts reuse the independent terminal-attempt cleanup
     * ledger and must not carry publication identity.</p>
     */
    public record RecoveryCleanupAuthorization(
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredential,
        ServerAttemptStatus terminalStatus,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public RecoveryCleanupAuthorization {
            binding = Objects.requireNonNull(binding, "binding");
            terminalStatus = Objects.requireNonNull(
                terminalStatus,
                "terminalStatus"
            );
            boolean published = terminalStatus == ServerAttemptStatus.SUCCEEDED;
            if (published) {
                authorizationHandle = BimWorkerProtocolV1.requireHandle(
                    authorizationHandle,
                    "bimcleanupauth_",
                    "authorizationHandle"
                );
                cleanupCredential = BimWorkerProtocolV1.requireCredential(
                    cleanupCredential,
                    "bimcleanup_",
                    "cleanupCredential"
                );
                publicationHandle = BimWorkerProtocolV1.requireHandle(
                    publicationHandle,
                    "bimpublication_",
                    "publicationHandle"
                );
                batchHandle = BimWorkerProtocolV1.requireHandle(
                    batchHandle,
                    "bimbatch_",
                    "batchHandle"
                );
                artifactSetDigest = requireDigest(
                    artifactSetDigest,
                    "artifactSetDigest"
                );
            } else {
                if (terminalStatus != ServerAttemptStatus.RETRYABLE_FAILED
                    && terminalStatus != ServerAttemptStatus.FINAL_FAILED
                    && terminalStatus != ServerAttemptStatus.CANCELED) {
                    throw new IllegalArgumentException(
                        "recovery cleanup requires a safely cleanable terminal status"
                    );
                }
                authorizationHandle = BimWorkerProtocolV1.requireHandle(
                    authorizationHandle,
                    "bimattemptcleanupauth_",
                    "authorizationHandle"
                );
                cleanupCredential = BimWorkerProtocolV1.requireCredential(
                    cleanupCredential,
                    "bimattemptcleanup_",
                    "cleanupCredential"
                );
                if (publicationHandle != null
                    || batchHandle != null
                    || artifactSetDigest != null) {
                    throw new IllegalArgumentException(
                        "terminal-attempt cleanup cannot carry publication identity"
                    );
                }
            }
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException(
                    "recovery cleanup authorization must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "RecoveryCleanupAuthorization[binding=" + binding
                + ", authorizationHandle=" + authorizationHandle
                + ", cleanupCredential=<redacted>, terminalStatus="
                + terminalStatus + ", publicationHandle="
                + publicationHandle + ", batchHandle=" + batchHandle
                + ", artifactSetDigest=" + artifactSetDigest
                + ", issuedAt=" + issuedAt + ", expiresAt="
                + expiresAt + "]";
        }
    }

    public record RecoveryDecision(
        String attemptHandle,
        RecoveryAction action,
        BimWorkerAttemptContracts.ClaimedAttempt refreshedAttempt,
        AttemptExecutionDescriptor execution,
        RecoveryCleanupAuthorization cleanupAuthorization
    ) {
        public RecoveryDecision(
            String attemptHandle,
            RecoveryAction action,
            BimWorkerAttemptContracts.ClaimedAttempt refreshedAttempt,
            AttemptExecutionDescriptor execution
        ) {
            this(
                attemptHandle,
                action,
                refreshedAttempt,
                execution,
                null
            );
        }

        public RecoveryDecision {
            attemptHandle = BimWorkerProtocolV1.requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            action = Objects.requireNonNull(action, "action");
            boolean resumed = action == RecoveryAction.RESUME;
            if (resumed != (refreshedAttempt != null)
                || resumed != (execution != null)) {
                throw new IllegalArgumentException(
                    "only RESUME requires a refreshedAttempt and execution descriptor"
                );
            }
            if (refreshedAttempt != null
                && !attemptHandle.equals(refreshedAttempt.attemptHandle())) {
                throw new IllegalArgumentException(
                    "refreshedAttempt must match attemptHandle"
                );
            }
            if (resumed && cleanupAuthorization != null) {
                throw new IllegalArgumentException(
                    "RESUME cannot carry cleanup authorization"
                );
            }
            if (action == RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION
                && (cleanupAuthorization == null
                    || cleanupAuthorization.terminalStatus()
                        != ServerAttemptStatus.SUCCEEDED)) {
                throw new IllegalArgumentException(
                    "published recovery requires cleanup authorization"
                );
            }
            if (action == RecoveryAction.STOP_AND_QUARANTINE
                && cleanupAuthorization != null
                && cleanupAuthorization.terminalStatus()
                    == ServerAttemptStatus.SUCCEEDED) {
                throw new IllegalArgumentException(
                    "quarantine cleanup cannot carry published authorization"
                );
            }
            if (cleanupAuthorization != null
                && !attemptHandle.equals(
                    cleanupAuthorization.binding().attemptHandle()
                )) {
                throw new IllegalArgumentException(
                    "cleanup authorization must match attemptHandle"
                );
            }
        }
    }

    public record AttemptFinalResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String attemptHandle,
        ServerAttemptStatus serverStatus,
        boolean accepted,
        Instant serverTime
    ) {
        public AttemptFinalResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            attemptHandle = BimWorkerProtocolV1.requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            serverStatus = Objects.requireNonNull(
                serverStatus,
                "serverStatus"
            );
            if (!serverStatus.terminal()) {
                throw new IllegalArgumentException(
                    "a final response requires a terminal server status"
                );
            }
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    public record AttemptRecoveryResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        List<RecoveryDecision> decisions,
        Instant serverTime
    ) {
        public AttemptRecoveryResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            decisions = List.copyOf(Objects.requireNonNull(
                decisions,
                "decisions"
            ));
            HashSet<String> handles = new HashSet<>();
            for (RecoveryDecision decision : decisions) {
                if (!handles.add(decision.attemptHandle())) {
                    throw new IllegalArgumentException(
                        "recovery response cannot repeat an attemptHandle"
                    );
                }
                if (decision.refreshedAttempt() != null
                    && !nodeId.equals(
                        decision.refreshedAttempt().nodeId()
                    )) {
                    throw new IllegalArgumentException(
                        "resumed attempt must belong to the responding node"
                    );
                }
                if (decision.cleanupAuthorization() != null
                    && !nodeId.equals(
                        decision.cleanupAuthorization().binding().nodeId()
                    )) {
                    throw new IllegalArgumentException(
                        "cleanup authorization must belong to the responding node"
                    );
                }
            }
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    public record NodeRegistrationResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        RegistrationDecision decision,
        Instant nextHeartbeatAt,
        Instant serverTime
    ) {
        public NodeRegistrationResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            decision = Objects.requireNonNull(decision, "decision");
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
            if (decision == RegistrationDecision.ACCEPTED) {
                if (nextHeartbeatAt == null
                    || !nextHeartbeatAt.isAfter(serverTime)) {
                    throw new IllegalArgumentException(
                        "ACCEPTED requires a future nextHeartbeatAt"
                    );
                }
            } else if (nextHeartbeatAt != null) {
                throw new IllegalArgumentException(
                    "a non-accepted registration cannot schedule heartbeat"
                );
            }
        }
    }

    public record NodeHeartbeatResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        HeartbeatDirective directive,
        Instant nextHeartbeatAt,
        Instant serverTime
    ) {
        public NodeHeartbeatResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            directive = Objects.requireNonNull(directive, "directive");
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
            if (nextHeartbeatAt == null
                || !nextHeartbeatAt.isAfter(serverTime)) {
                throw new IllegalArgumentException(
                    "heartbeat response requires a future nextHeartbeatAt"
                );
            }
        }
    }

    public record NodeDrainResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String nodeId,
        boolean accepted,
        Instant serverTime
    ) {
        public NodeDrainResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            nodeId = BimWorkerProtocolV1.requireHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                field + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }

    private static String requireSafeText(
        String value,
        String field,
        int maxLength
    ) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(
                field + " must contain between one and " + maxLength
                    + " characters"
            );
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                field + " must not contain control characters"
            );
        }
        return normalized;
    }
}
