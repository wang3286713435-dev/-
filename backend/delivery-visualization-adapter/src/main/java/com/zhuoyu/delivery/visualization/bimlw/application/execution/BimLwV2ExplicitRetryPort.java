package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.util.Objects;

/** Explicitly requeues one exact, already-failed BIM-LW target. */
public interface BimLwV2ExplicitRetryPort {

    ExplicitRetryResult requeue(ExplicitRetryCommand command);

    enum ExplicitRetryResult {
        REQUEUED,
        NOT_RETRYABLE,
        NOT_ADMITTED
    }

    record ExplicitRetryCommand(
        long jobId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        public ExplicitRetryCommand {
            if (jobId <= 0L || projectId <= 0L || modelId <= 0L
                || fileId <= 0L || revisionId <= 0L
                || sourceRevisionObjectId <= 0L || sourceObjectVersionId <= 0L
                || sourceStorageObjectId <= 0L || sourceSizeBytes <= 0L) {
                throw new IllegalArgumentException("BIM-LW explicit retry identity is invalid");
            }
            sourceChecksum = Objects.requireNonNull(sourceChecksum, "sourceChecksum");
            if (!sourceChecksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("BIM-LW explicit retry checksum is invalid");
            }
        }
    }
}
