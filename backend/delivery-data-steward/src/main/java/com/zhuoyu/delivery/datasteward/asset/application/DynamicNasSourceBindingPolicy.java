package com.zhuoyu.delivery.datasteward.asset.application;

final class DynamicNasSourceBindingPolicy {

    static final String GOVERNANCE_RULE_VERSION = "M3Y5A2-D1-R1";

    String contentState(
        String authorityMode,
        int stableObservationCount,
        long sizeBytes,
        long sourceMtimeMillis,
        Long objectifiedSizeBytes,
        Long objectifiedSourceMtimeMillis
    ) {
        boolean objectifiedSnapshotExists =
            objectifiedSizeBytes != null && objectifiedSourceMtimeMillis != null;
        if (!objectifiedSnapshotExists) {
            return stableObservationCount >= 2 ? "NEW_CONTENT_READY" : "AWAITING_STABILITY";
        }
        boolean changed = objectifiedSizeBytes != sizeBytes
            || objectifiedSourceMtimeMillis != sourceMtimeMillis;
        if (!changed) {
            return "IN_SYNC";
        }
        if ("PLATFORM_PRIMARY".equalsIgnoreCase(authorityMode)) {
            return "EXTERNAL_VERSION_CANDIDATE";
        }
        return stableObservationCount >= 2 ? "CONTENT_CHANGE_READY" : "CONTENT_CHANGE_PENDING";
    }

    int nextStableObservationCount(
        long previousSizeBytes,
        long previousMtimeMillis,
        int previousCount,
        long observedSizeBytes,
        long observedMtimeMillis
    ) {
        if (previousSizeBytes == observedSizeBytes && previousMtimeMillis == observedMtimeMillis) {
            return Math.max(1, previousCount + 1);
        }
        return 1;
    }

    boolean canApplyRelocation(RelocationEvidence evidence) {
        return evidence != null
            && evidence.completeRecursiveScan()
            && evidence.successfulScan()
            && evidence.stableObservationCount() >= 2
            && evidence.fullSha256()
            && evidence.sameProject()
            && evidence.uniqueCandidate()
            && evidence.sourceMissingOrInvalid()
            && evidence.lifecycleActive()
            && !evidence.businessReferenceConflict()
            && !evidence.multipleActivePaths();
    }

    record RelocationEvidence(
        boolean completeRecursiveScan,
        boolean successfulScan,
        int stableObservationCount,
        boolean fullSha256,
        boolean sameProject,
        boolean uniqueCandidate,
        boolean sourceMissingOrInvalid,
        boolean lifecycleActive,
        boolean businessReferenceConflict,
        boolean multipleActivePaths
    ) {
    }
}
