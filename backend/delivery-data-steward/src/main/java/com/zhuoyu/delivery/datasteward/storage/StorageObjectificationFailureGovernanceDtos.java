package com.zhuoyu.delivery.datasteward.storage;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class StorageObjectificationFailureGovernanceDtos {

    private StorageObjectificationFailureGovernanceDtos() {
    }

    public record ReclassificationDryRunRequest(
        List<Long> itemIds
    ) {
    }

    public record ReclassificationExecuteRequest(
        List<Long> itemIds,
        Boolean confirmed,
        Boolean scheduleRetry
    ) {
    }

    public record ReclassificationItem(
        Long itemId,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String failureCode,
        String failureCategory,
        String disposition,
        Boolean retryEligible,
        String reason,
        String suggestedAction,
        Instant lastEvidenceAt
    ) {
    }

    public record ReclassificationResponse(
        Boolean dryRun,
        Integer scannedCount,
        Integer updatedCount,
        Integer retryCandidateCount,
        Integer scheduledRetryCount,
        Map<String, Long> dispositionCounts,
        List<ReclassificationItem> items
    ) {
    }
}
