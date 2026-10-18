package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Canonical, secret-free digest of one control request. */
final class BimWorkerRemoteControlRequestDigest {

    private BimWorkerRemoteControlRequestDigest() {
    }

    static String registration(
        BimWorkerControlContracts.NodeRegistrationRequest request
    ) {
        Canonical canonical = new Canonical("NODE_REGISTER", request.metadata());
        BimWorkerNodeContracts.CapabilityReport report = request.report();
        canonical.add(report.nodeId())
            .add(report.agentVersion())
            .add(report.agentBuildDigest())
            .add(report.operatingSystem())
            .add(report.operatingSystemBuild());
        report.capabilities().stream().sorted().forEach(capability ->
            canonical.add(capability.name())
        );
        report.tools().forEach(tool -> canonical
            .add(tool.tool().name())
            .add(tool.version())
            .add(tool.buildDigest()));
        resources(canonical, report.resources());
        canonical.add(report.observedAt().toString());
        return canonical.digest();
    }

    static String nodeHeartbeat(
        BimWorkerControlContracts.NodeHeartbeatRequest request
    ) {
        Canonical canonical = new Canonical(
            "NODE_HEARTBEAT",
            request.metadata()
        ).add(request.nodeId()).add(request.state().name());
        request.attempts().forEach(attempt -> {
            binding(canonical, attempt.binding());
            canonical.add(attempt.phase().name());
            progress(
                canonical,
                attempt.progressBasisPoints(),
                attempt.observedAt(),
                attempt.detailPhase(),
                attempt.completedUnits(),
                attempt.totalUnits(),
                attempt.loadedBytes(),
                attempt.totalBytes()
            );
        });
        resources(canonical, request.resources());
        return canonical.digest();
    }

    static String nodeDrain(BimWorkerControlContracts.NodeDrainRequest request) {
        return new Canonical("NODE_DRAIN", request.metadata())
            .add(request.nodeId())
            .add(request.mode().name())
            .add(request.reason().name())
            .digest();
    }

    static String claim(BimWorkerControlContracts.AttemptClaimRequest request) {
        Canonical canonical = new Canonical("ATTEMPT_CLAIM", request.metadata())
            .add(request.nodeId())
            .add(request.agentBuildDigest());
        request.capabilities().forEach(capability ->
            canonical.add(capability.name())
        );
        return canonical
            .add(request.availableRvtSlots())
            .add(request.availableIfcSlots())
            .digest();
    }

    static String leaseRenew(
        BimWorkerControlContracts.AttemptLeaseRenewRequest request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_HEARTBEAT",
            request.metadata()
        );
        binding(canonical, request.binding());
        canonical
            .add(JdbcBimWorkerRemoteControlLedger.sha256(
                request.attemptCredential()
            ))
            .add(request.phase().name());
        progress(
            canonical,
            request.progressBasisPoints(),
            request.observedAt(),
            request.detailPhase(),
            request.completedUnits(),
            request.totalUnits(),
            request.loadedBytes(),
            request.totalBytes()
        );
        return canonical.digest();
    }

    static String finalStatus(
        BimWorkerControlContracts.AttemptFinalReport request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_FINAL_STATUS",
            request.metadata()
        );
        binding(canonical, request.binding());
        return canonical
            .add(JdbcBimWorkerRemoteControlLedger.sha256(
                request.attemptCredential()
            ))
            .add(request.status().name())
            .addNullable(request.failureCode())
            .addNullable(request.failureSummary())
            .addNullable(request.evidenceDigest())
            .add(request.finishedAt().toString())
            .digest();
    }

    static String cancelAcknowledgement(
        BimWorkerControlContracts.AttemptCancelAcknowledgement request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_CANCEL_ACK",
            request.metadata()
        );
        binding(canonical, request.binding());
        return canonical
            .add(JdbcBimWorkerRemoteControlLedger.sha256(
                request.attemptCredential()
            ))
            .add(request.reason().name())
            .add(request.interruptedPhase().name())
            .add(request.acknowledgedAt().toString())
            .digest();
    }

    static String terminalCleanupAuthorization(
        BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationRequest
            request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE",
            request.metadata()
        );
        binding(canonical, request.binding());
        return canonical.add(JdbcBimWorkerRemoteControlLedger.sha256(
            request.attemptCredential()
        )).digest();
    }

    static String terminalCleanupAcknowledgement(
        BimWorkerControlContracts.AttemptTerminalCleanupAcknowledgement request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_TERMINAL_CLEANUP_ACK",
            request.metadata()
        );
        binding(canonical, request.binding());
        return canonical
            .add(request.authorizationHandle())
            .add(JdbcBimWorkerRemoteControlLedger.sha256(
                request.cleanupCredential()
            ))
            .add(request.result().name())
            .addNullable(request.failureCode())
            .addNullable(request.failureSummary())
            .add(request.evidenceDigest())
            .add(request.completedAt().toString())
            .digest();
    }

    static String recovery(
        BimWorkerControlContracts.AttemptRecoveryRequest request
    ) {
        Canonical canonical = new Canonical(
            "ATTEMPT_RECOVERY",
            request.metadata()
        ).add(request.nodeId());
        request.candidates().forEach(candidate -> {
            binding(canonical, candidate.binding());
            canonical.add(candidate.localPhase().name())
                .add(candidate.localStateDigest())
                .add(candidate.observedAt().toString());
        });
        return canonical.digest();
    }

    private static void binding(
        Canonical canonical,
        BimWorkerProtocolV1.WorkerBinding binding
    ) {
        canonical.add(binding.nodeId())
            .add(binding.attemptHandle())
            .add(binding.leaseEpoch())
            .add(binding.fencingTokenDigest());
    }

    private static void resources(
        Canonical canonical,
        BimWorkerNodeContracts.ResourceCapacity resources
    ) {
        canonical.add(resources.cpuCores())
            .add(resources.logicalProcessors())
            .add(resources.totalMemoryBytes())
            .add(resources.freeMemoryBytes())
            .add(resources.totalWorkDiskBytes())
            .add(resources.freeWorkDiskBytes())
            .add(resources.maxRvtSlots())
            .add(resources.maxIfcSlots())
            .add(resources.maxDownloadSlots())
            .add(resources.maxUploadSlots());
    }

    private static void progress(
        Canonical canonical,
        Integer progressBasisPoints,
        java.time.Instant observedAt,
        BimWorkerControlContracts.AttemptDetailPhase detailPhase,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes
    ) {
        canonical
            .addNullable(stringValue(progressBasisPoints))
            .addNullable(observedAt == null ? null : observedAt.toString())
            .addNullable(detailPhase == null ? null : detailPhase.name())
            .addNullable(stringValue(completedUnits))
            .addNullable(stringValue(totalUnits))
            .addNullable(stringValue(loadedBytes))
            .addNullable(stringValue(totalBytes));
    }

    private static String stringValue(Number value) {
        return value == null ? null : value.toString();
    }

    private static final class Canonical {
        private final StringBuilder value = new StringBuilder();

        private Canonical(
            String operation,
            BimWorkerProtocolV1.Metadata metadata
        ) {
            add(operation)
                .add(metadata.contractVersion())
                .add(metadata.requestId())
                .add(metadata.sentAt().toString());
        }

        private Canonical add(String field) {
            String safe = field == null ? "" : field;
            value.append(safe.length()).append(':').append(safe).append(';');
            return this;
        }

        private Canonical addNullable(String field) {
            return field == null ? add("<NULL>") : add(field);
        }

        private Canonical add(long field) {
            return add(Long.toString(field));
        }

        private String digest() {
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        value.toString().getBytes(StandardCharsets.UTF_8)
                    )
                );
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    impossible
                );
            }
        }
    }
}
