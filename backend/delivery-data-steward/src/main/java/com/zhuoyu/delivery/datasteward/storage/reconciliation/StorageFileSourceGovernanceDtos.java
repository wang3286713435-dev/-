package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.time.Instant;
import java.util.List;

public final class StorageFileSourceGovernanceDtos {

    private StorageFileSourceGovernanceDtos() {
    }

    public record GovernanceGroupListResponse(
        long totalGroups,
        long affectedFileCount,
        int manualGroupTarget,
        boolean overTarget,
        List<GovernanceGroupItemResponse> items
    ) {
    }

    public record GovernanceGroupItemResponse(
        String groupId,
        Long projectId,
        String projectCode,
        String projectName,
        String issueType,
        String disposition,
        String confidence,
        String representativeFileName,
        long affectedFileCount,
        int candidateCount,
        String reason,
        String suggestedAction,
        String status,
        Instant lastEvidenceAt,
        long rowVersion,
        List<String> allowedActions
    ) {
    }

    public record GovernanceGroupDetailResponse(
        String groupId,
        Long projectId,
        String projectCode,
        String projectName,
        String issueType,
        String disposition,
        String confidence,
        String representativeFileName,
        long affectedFileCount,
        int candidateCount,
        String reason,
        String suggestedAction,
        String status,
        Instant lastEvidenceAt,
        long rowVersion,
        List<String> allowedActions,
        List<GovernanceCandidateResponse> candidates,
        List<GovernanceGroupMemberResponse> members
    ) {
    }

    public record GovernanceGroupMemberResponse(
        String memberId,
        String fileName,
        String issueType,
        String disposition,
        String confidence,
        String status,
        Instant lastEvidenceAt,
        long rowVersion,
        List<GovernanceCandidateResponse> candidates
    ) {
    }

    public record GovernanceCandidateResponse(
        String candidateId,
        String fileName,
        Long sizeBytes,
        String lifecycleStatus
    ) {
    }

    public record GovernanceGroupResolveRequest(
        String action,
        String candidateId,
        Boolean confirmed,
        Long rowVersion,
        String note
    ) {
    }

    public record GovernanceRecoveryRequest(
        Boolean confirmed,
        Long rowVersion,
        String note
    ) {
    }

    public record GovernanceRecoveryResponse(
        Long executionId,
        Long projectId,
        String action,
        String status
    ) {
    }
}
