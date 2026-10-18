package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/** Frozen version and common metadata for the Windows BIM worker wire protocol. */
public final class BimWorkerProtocolV1 {

    public static final String VERSION = "bim-worker-control/1";
    private static final Pattern REQUEST_ID = Pattern.compile(
        "bimrequest_[0-9a-f]{64}"
    );

    private BimWorkerProtocolV1() {
    }

    public record Metadata(
        String contractVersion,
        String requestId,
        Instant sentAt
    ) {
        public Metadata {
            if (!VERSION.equals(contractVersion)) {
                throw new IllegalArgumentException(
                    "contractVersion must be " + VERSION
                );
            }
            if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) {
                throw new IllegalArgumentException(
                    "requestId must be an opaque bimrequest_ handle"
                );
            }
            sentAt = Objects.requireNonNull(sentAt, "sentAt");
        }
    }

    public record WorkerBinding(
        String nodeId,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest
    ) {
        public WorkerBinding {
            nodeId = requireHandle(nodeId, "bimnode_", "nodeId");
            attemptHandle = requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            if (leaseEpoch <= 0L) {
                throw new IllegalArgumentException(
                    "leaseEpoch must be positive"
                );
            }
            if (fencingTokenDigest == null
                || !fencingTokenDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "fencingTokenDigest must be a lowercase SHA-256 digest"
                );
            }
        }
    }

    static String requireHandle(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.matches(Pattern.quote(prefix) + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                field + " must be an opaque " + prefix + " handle"
            );
        }
        return value;
    }

    static String requireCredential(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.matches(Pattern.quote(prefix) + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                field + " must be an opaque 256-bit credential"
            );
        }
        return value;
    }
}
