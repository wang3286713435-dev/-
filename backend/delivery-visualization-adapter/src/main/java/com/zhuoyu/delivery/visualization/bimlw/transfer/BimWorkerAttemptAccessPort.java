package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/** Revalidates one external node against the authoritative attempt ledger. */
public interface BimWorkerAttemptAccessPort {

    AuthorizedAttempt authorize(AuthorizationRequest request);

    default boolean requiresAuthenticatedClaimContext(long projectId) { return false; }

    default void lockTemporaryClaimScope(String authenticatedNodeHandle) { }

    default void lockTemporaryWriteScope(String authenticatedNodeHandle, String attemptHandle) { }

    record AuthorizationRequest(
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential
    ) {
        public AuthorizationRequest {
            binding = Objects.requireNonNull(binding, "binding");
            if (!binding.nodeId().equals(authenticatedNodeId)) {
                throw new IllegalArgumentException(
                    "authenticated node must match the worker binding"
                );
            }
            if (attemptCredential == null
                || !attemptCredential.matches("bimcred_[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "attemptCredential must be an opaque 256-bit credential"
                );
            }
        }

        @Override
        public String toString() {
            return "AuthorizationRequest[authenticatedNodeId="
                + authenticatedNodeId
                + ", binding="
                + binding
                + ", attemptCredential=<redacted>]";
        }
    }

    record AuthorizedAttempt(
        long attemptId,
        long jobId,
        long projectId,
        String fencingToken,
        String leaseOwner,
        BimWorkerProtocolV1.WorkerBinding binding,
        BimWorkerAttemptContracts.SourceDescriptor source,
        Instant leaseExpiresAt
    ) {
        public AuthorizedAttempt {
            if (attemptId <= 0L || jobId <= 0L || projectId <= 0L) {
                throw new IllegalArgumentException(
                    "attemptId, jobId and projectId must be positive"
                );
            }
            if (fencingToken == null
                || !fencingToken.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "fencingToken must be an opaque 256-bit token"
                );
            }
            leaseOwner = Objects.requireNonNull(
                leaseOwner,
                "leaseOwner"
            ).trim();
            if (leaseOwner.isEmpty() || leaseOwner.length() > 128) {
                throw new IllegalArgumentException(
                    "leaseOwner must contain 1 to 128 characters"
                );
            }
            binding = Objects.requireNonNull(binding, "binding");
            if (!MessageDigest.isEqual(
                sha256(fencingToken).getBytes(StandardCharsets.US_ASCII),
                binding.fencingTokenDigest().getBytes(
                    StandardCharsets.US_ASCII
                )
            )) {
                throw new IllegalArgumentException(
                    "fencingToken does not match the worker binding"
                );
            }
            source = Objects.requireNonNull(source, "source");
            leaseExpiresAt = Objects.requireNonNull(
                leaseExpiresAt,
                "leaseExpiresAt"
            );
        }

        @Override
        public String toString() {
            return "AuthorizedAttempt[attemptId="
                + attemptId
                + ", jobId="
                + jobId
                + ", projectId="
                + projectId
                + ", fencingToken=<redacted>, leaseOwner=<redacted>, binding="
                + binding
                + ", source="
                + source
                + ", leaseExpiresAt="
                + leaseExpiresAt
                + "]";
        }

        private static String sha256(String value) {
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        value.getBytes(StandardCharsets.UTF_8)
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
