package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.util.Objects;

public final class BimWorkerNodeActivationMaintenancePolicy {

    public static final String REASON = "CONTROLLED_TRIAL_ENABLEMENT";

    private BimWorkerNodeActivationMaintenancePolicy() {
    }

    public static Decision decide(Snapshot snapshot) {
        Snapshot safe = Objects.requireNonNull(snapshot, "snapshot");
        if (safe.expectedNodeId() != safe.nodeId()) {
            throw rejected("worker node id differs from the exact fence");
        }
        if (!safe.expectedNodeHandle().equals(safe.nodeHandle())) {
            throw rejected("worker node handle differs from the exact fence");
        }
        if (!"PAUSED".equals(safe.status())) {
            throw rejected("worker node is not PAUSED");
        }
        if (!"WINDOWS_ONE_STOP".equals(safe.nodeKind())) {
            throw rejected("worker node is not the approved Windows kind");
        }
        if (safe.expectedRowVersion() != safe.rowVersion()) {
            throw rejected("worker node row version differs from the exact fence");
        }
        if (safe.expectedMaxConcurrency() != safe.maxConcurrency()
            || safe.maxConcurrency() != 1) {
            throw rejected("worker node concurrency is not exactly one");
        }
        if (safe.activeCertificateCount() != 1) {
            throw rejected("worker node must have exactly one valid ACTIVE certificate");
        }
        if (safe.activeBindingCount() != 0) {
            throw rejected("worker node still has an ACTIVE attempt binding");
        }
        return Decision.ACTIVATE;
    }

    private static IllegalStateException rejected(String reason) {
        return new IllegalStateException(
            "BIM worker node activation maintenance rejected: " + reason
        );
    }

    public enum Decision {
        ACTIVATE
    }

    public record Snapshot(
        long expectedNodeId,
        String expectedNodeHandle,
        long expectedRowVersion,
        int expectedMaxConcurrency,
        long nodeId,
        String nodeHandle,
        String status,
        String nodeKind,
        long rowVersion,
        int maxConcurrency,
        int activeCertificateCount,
        int activeBindingCount
    ) {
        public Snapshot {
            expectedNodeHandle = Objects.requireNonNull(
                expectedNodeHandle, "expectedNodeHandle"
            );
            nodeHandle = Objects.requireNonNull(nodeHandle, "nodeHandle");
            status = Objects.requireNonNull(status, "status");
            nodeKind = Objects.requireNonNull(nodeKind, "nodeKind");
        }

        public Snapshot withNodeHandle(String value) {
            return copy(value, status, nodeKind, rowVersion, maxConcurrency,
                activeCertificateCount, activeBindingCount);
        }

        public Snapshot withStatus(String value) {
            return copy(nodeHandle, value, nodeKind, rowVersion, maxConcurrency,
                activeCertificateCount, activeBindingCount);
        }

        public Snapshot withNodeKind(String value) {
            return copy(nodeHandle, status, value, rowVersion, maxConcurrency,
                activeCertificateCount, activeBindingCount);
        }

        public Snapshot withRowVersion(long value) {
            return copy(nodeHandle, status, nodeKind, value, maxConcurrency,
                activeCertificateCount, activeBindingCount);
        }

        public Snapshot withMaxConcurrency(int value) {
            return copy(nodeHandle, status, nodeKind, rowVersion, value,
                activeCertificateCount, activeBindingCount);
        }

        public Snapshot withActiveCertificateCount(int value) {
            return copy(nodeHandle, status, nodeKind, rowVersion, maxConcurrency,
                value, activeBindingCount);
        }

        public Snapshot withActiveBindingCount(int value) {
            return copy(nodeHandle, status, nodeKind, rowVersion, maxConcurrency,
                activeCertificateCount, value);
        }

        private Snapshot copy(
            String actualHandle,
            String actualStatus,
            String actualNodeKind,
            long actualRowVersion,
            int actualMaxConcurrency,
            int certificateCount,
            int bindingCount
        ) {
            return new Snapshot(
                expectedNodeId, expectedNodeHandle, expectedRowVersion,
                expectedMaxConcurrency, nodeId, actualHandle, actualStatus,
                actualNodeKind, actualRowVersion, actualMaxConcurrency, certificateCount,
                bindingCount
            );
        }
    }
}
