package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class StorageReconciliationDtos {

    private StorageReconciliationDtos() {
    }

    public record ReferenceCounts(
        long ownershipCount,
        long deliveryBindingCount,
        long modelIntegrationCount,
        long activeObjectVersionCount,
        long anyReferenceCount
    ) {
    }

    public record MappingScanStatus(
        int enabledMappingCount,
        int reachableMappingCount,
        int unreachableMappingCount,
        int completeSuccessfulMappingCount,
        int sourceStateGateVerifiedMappingCount,
        String sourceStateGateVersion,
        String status,
        Instant latestCompletedAt
    ) {
    }

    public record RelocationCandidate(
        Long fileId,
        String assetUuid,
        String fileName,
        long sizeBytes,
        String observedSourceState,
        String matchStatus,
        List<Long> matchedFileIds,
        String pathHint,
        String pathDigest
    ) {
    }

    public record ProjectSummary(
        Long projectId,
        String projectCode,
        String projectName,
        long totalCount,
        long nasSourceCount,
        long nonNasExcludedCount,
        long objectStorageNativeCount,
        long metadataOnlyCount,
        long currentReadableCount,
        long objectifiedCount,
        long nasOnlyCount,
        Map<String, Long> sourceStateCounts,
        long missingCandidateCount,
        long relocationCandidateCount
    ) {
    }

    public record OverviewResponse(
        boolean dryRun,
        String reportCode,
        int totalProjectCount,
        long totalCount,
        long nasSourceCount,
        long nonNasExcludedCount,
        long objectStorageNativeCount,
        long metadataOnlyCount,
        long currentReadableCount,
        long objectifiedCount,
        long nasOnlyCount,
        Map<String, Long> sourceStateCounts,
        long missingCandidateCount,
        long relocationCandidateCount,
        Instant checkedAt,
        List<ProjectSummary> projects
    ) {
    }

    public record ProjectResponse(
        boolean dryRun,
        boolean physicalCheckPerformed,
        boolean packageGenerated,
        String reportCode,
        Long projectId,
        String projectCode,
        String projectName,
        long totalCount,
        long nasSourceCount,
        long nonNasExcludedCount,
        long objectStorageNativeCount,
        long metadataOnlyCount,
        long currentReadableCount,
        long objectifiedCount,
        long nasOnlyCount,
        Map<String, Long> sourceStateCounts,
        Map<String, Long> observedSourceStateCounts,
        long missingCandidateCount,
        long uniqueRelocationCandidateCount,
        long ambiguousCandidateCount,
        long noMatchCount,
        ReferenceCounts references,
        MappingScanStatus scan,
        boolean m3y2Eligible,
        Instant checkedAt,
        List<RelocationCandidate> candidates
    ) {
    }
}
