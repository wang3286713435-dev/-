package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Resolves an authenticated mTLS certificate to one active remote node. */
public interface BimWorkerNodeCertificateRepository {

    Optional<ActiveNodeCertificate> resolveActiveNodeByFingerprint(
        String sha256Fingerprint,
        Instant authenticatedAt
    );

    record ActiveNodeCertificate(
        long certificateId,
        long nodeId,
        String nodeHandle,
        int maxConcurrency
    ) {
        public ActiveNodeCertificate {
            if (certificateId < 1 || nodeId < 1) {
                throw new IllegalArgumentException(
                    "certificate and node ids must be positive"
                );
            }
            nodeHandle = Objects.requireNonNull(nodeHandle, "nodeHandle");
            if (!nodeHandle.matches("^bimnode_[0-9a-f]{64}$")) {
                throw new IllegalArgumentException("invalid node handle");
            }
            if (maxConcurrency < 1 || maxConcurrency > 64) {
                throw new IllegalArgumentException(
                    "node concurrency must be between 1 and 64"
                );
            }
        }
    }
}
