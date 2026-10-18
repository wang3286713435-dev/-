package com.zhuoyu.delivery.visualization.bimlw.transfer;

import java.time.Instant;
import java.util.Objects;

/**
 * Atomically consumes one authenticated worker request identity.
 *
 * <p>The production adapter must be shared by every DataHub instance. An
 * in-memory implementation is only suitable for isolated unit tests.</p>
 */
public interface BimWorkerRequestReplayPort {

    boolean consume(Request request);

    enum Operation {
        SOURCE_EXPORT_TICKET,
        ARTIFACT_UPLOAD_CREATE
    }

    record Request(
        String nodeId,
        String requestId,
        Operation operation,
        Instant sentAt,
        Instant receivedAt
    ) {
        public Request {
            if (nodeId == null || !nodeId.matches("bimnode_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("nodeId is invalid");
            }
            if (requestId == null
                || !requestId.matches("bimrequest_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("requestId is invalid");
            }
            operation = Objects.requireNonNull(operation, "operation");
            sentAt = Objects.requireNonNull(sentAt, "sentAt");
            receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
        }
    }
}
