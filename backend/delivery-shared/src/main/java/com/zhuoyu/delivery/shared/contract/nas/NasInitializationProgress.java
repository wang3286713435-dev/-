package com.zhuoyu.delivery.shared.contract.nas;

// Eligible/excluded/waiting are disjoint subsets of observed; problem is a subset of eligible.
// These are persisted engine counters, not estimated percentages or proof of a published generation.
public record NasInitializationProgress(
    long observed,
    long eligible,
    long objectified,
    long verified,
    long excluded,
    long waiting,
    long problem,
    long observedBytes,
    long verifiedBytes,
    boolean inventoryComplete,
    Long totalFiles,
    Long totalBytes,
    Long transferredBytes
) {
    public NasInitializationProgress(long observed, long eligible, long objectified, long verified,
        long excluded, long waiting, long problem, long observedBytes, long verifiedBytes) {
        this(observed, eligible, objectified, verified, excluded, waiting, problem, observedBytes, verifiedBytes,
            false, null, null, null);
    }
    public static NasInitializationProgress empty() {
        return new NasInitializationProgress(0, 0, 0, 0, 0, 0, 0, 0, 0);
    }
}
