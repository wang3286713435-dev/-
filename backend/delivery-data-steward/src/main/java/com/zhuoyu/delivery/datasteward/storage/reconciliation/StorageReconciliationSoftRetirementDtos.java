package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.time.Instant;
import java.util.List;

public final class StorageReconciliationSoftRetirementDtos {

    private StorageReconciliationSoftRetirementDtos() {
    }

    public record SoftRetirementRequest(
        List<Long> itemIds,
        Long batchVersion,
        String requestId,
        Boolean confirmed,
        String note
    ) {
    }

    public record RollbackRequest(
        Long executionVersion,
        String requestId,
        Boolean confirmed,
        String note
    ) {
    }

    public record SoftRetirementPreviewResponse(
        boolean dryRun,
        boolean persisted,
        Long batchId,
        Long projectId,
        long batchVersion,
        String requestId,
        int totalCount,
        int eligibleCount,
        int blockedCount,
        List<SoftRetirementPreviewItemResponse> rows,
        Instant checkedAt
    ) {
    }

    public record SoftRetirementPreviewItemResponse(
        Long itemId,
        Long sourceFileId,
        String sourceAssetUuid,
        String sourceFileName,
        Long candidateFileId,
        String candidateAssetUuid,
        String candidateFileName,
        String sourceState,
        String reviewStatus,
        boolean eligible,
        String blockedReason
    ) {
    }

    public record SoftRetirementExecutionResponse(
        Long executionId,
        Long batchId,
        Long projectId,
        String requestId,
        String status,
        int itemCount,
        String note,
        String failureCode,
        String failureReason,
        Long executedBy,
        Instant executedAt,
        Long rolledBackBy,
        Instant rolledBackAt,
        long executionVersion,
        List<SoftRetirementExecutionItemResponse> items
    ) {
    }

    public record SoftRetirementExecutionItemResponse(
        Long executionItemId,
        Long governanceItemId,
        Long sourceFileId,
        String sourceAssetUuid,
        String sourceFileName,
        Long candidateFileId,
        String candidateAssetUuid,
        String candidateFileName,
        String status
    ) {
    }
}
