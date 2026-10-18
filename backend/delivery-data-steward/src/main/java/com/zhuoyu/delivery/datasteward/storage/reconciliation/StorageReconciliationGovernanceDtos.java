package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.time.Instant;
import java.util.List;

public final class StorageReconciliationGovernanceDtos {

    private StorageReconciliationGovernanceDtos() {
    }

    public record ConfirmedRequest(Boolean confirmed) {
    }

    public record ReviewRequest(
        Boolean confirmed,
        String reviewStatus,
        String note,
        Long rowVersion
    ) {
    }

    public record RelocationSelectionRequest(
        Boolean confirmed,
        Long candidateFileId,
        String note,
        Long rowVersion
    ) {
    }

    public record RelocationCandidateResponse(
        Long fileId,
        String assetUuid,
        String fileName,
        long sizeBytes,
        String logicalDirectory,
        Instant updatedAt
    ) {
    }

    public record RelocationAmbiguityItemResponse(
        Long batchId,
        Long itemId,
        Long projectId,
        String sourceFileName,
        long sourceSizeBytes,
        String sourcePathHint,
        List<RelocationCandidateResponse> candidates,
        long rowVersion,
        Instant updatedAt
    ) {
    }

    public record GovernancePreviewResponse(
        boolean dryRun,
        boolean persisted,
        Long projectId,
        String projectCode,
        String projectName,
        String scanGateVersion,
        Instant scanCompletedAt,
        String scanGateStatus,
        boolean m3y2Eligible,
        String evidenceHash,
        long totalCount,
        long uniqueCount,
        long ambiguousCount,
        long noMatchCount,
        long blockedCount,
        Instant checkedAt
    ) {
    }

    public record GovernanceBatchResponse(
        Long batchId,
        Long projectId,
        String projectCode,
        String projectName,
        String scanGateVersion,
        Instant scanCompletedAt,
        String evidenceHash,
        String status,
        long totalCount,
        long uniqueCount,
        long ambiguousCount,
        long noMatchCount,
        long blockedCount,
        long batchVersion,
        Long createdBy,
        Long updatedBy,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    public record GovernanceItemResponse(
        Long itemId,
        Long batchId,
        Long projectId,
        Long sourceFileId,
        String sourceAssetUuid,
        String sourceFileName,
        long sourceSizeBytes,
        String sourcePathHint,
        String sourcePathDigest,
        Long candidateFileId,
        String candidateAssetUuid,
        String candidateFileName,
        Long candidateSizeBytes,
        List<Long> candidateFileIds,
        int candidateCount,
        String matchStatus,
        String reviewStatus,
        String blockCode,
        long ownershipReferenceCount,
        long deliveryReferenceCount,
        long modelReferenceCount,
        long activeObjectVersionCount,
        String sourceStateBefore,
        String evidenceHash,
        String reviewNote,
        Long reviewedBy,
        Instant reviewedAt,
        long rowVersion,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
