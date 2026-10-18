package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

public record BimLwV2AttemptClaim(
    long attemptId,
    long jobId,
    long leaseEpoch,
    String fencingToken
) {

    @Override
    public String toString() {
        return "BimLwV2AttemptClaim[attemptId=" + attemptId
            + ", jobId=" + jobId
            + ", leaseEpoch=" + leaseEpoch
            + ", fencingToken=<redacted>]";
    }
}
