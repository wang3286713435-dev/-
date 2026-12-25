package com.zhuoyu.delivery.collaboration.model;

import java.time.Instant;
import java.util.List;

public interface CollaborationModelOverlayGateway {

    List<OverlaySummaryDto> listOverlays(long projectId);

    List<OverlayCandidateDto> listCandidates(long projectId);

    List<OverlayJobDto> listOverlayJobs(long projectId);

    OverlayJobSubmissionDto submitOverlayJob(long userId, long projectId, CreateOverlayInput request);

    OverlayJobDto retryOverlayJob(long userId, long projectId, String jobHandle);

    void cancelOverlayJob(long userId, long projectId, String jobHandle);

    OverlayDetailDto getOverlay(long projectId, String overlayHandle);

    OverlayDetailDto createOverlay(long userId, long projectId, CreateOverlayInput request);

    OverlayDetailDto extendOverlay(long userId, long projectId, String overlayHandle, ExtendOverlayInput request);

    void archiveOverlay(long userId, long projectId, String overlayHandle);

    OverlayMemberDto saveMemberAlignment(
        long userId,
        long projectId,
        String overlayHandle,
        String memberKey,
        UpdateMemberAlignmentInput request
    );

    ReviewHandoffDto issueReviewHandoff(long userId, long projectId);

    record TransformDto(
        double dx,
        double dy,
        double dz,
        double yawDeg,
        double[] pivot,
        String method,
        String updatedBy,
        Instant updatedAt
    ) {
    }

    record DiagnosticDto(
        String strategy,
        String reasonCode,
        String message,
        Double estimatedDistanceMeters,
        Double storeyElevationDeltaMeters,
        double[] suggestedBringNearOffset
    ) {
    }

    record OverlayMemberDto(
        String memberKey,
        String fileId,
        String revisionId,
        String modelId,
        String artifactSetDigest,
        String displayName,
        String disciplineCode,
        String disciplineName,
        String fileName,
        boolean isReference,
        boolean visibleDefault,
        int sortOrder,
        String alignmentMode,
        TransformDto autoTransform,
        TransformDto manualTransform,
        TransformDto effectiveTransform,
        DiagnosticDto diagnostic,
        String updatedByLabel
    ) {
    }

    record OverlaySummaryDto(
        String overlayHandle,
        String projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String status,
        String overallAlignmentMode,
        int memberCount,
        List<String> disciplineNames,
        String viewerUrl,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        boolean expired,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record OverlayDetailDto(
        String overlayHandle,
        String projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String status,
        String overallAlignmentMode,
        String shareHandle,
        String viewerUrl,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        boolean expired,
        List<OverlayMemberDto> members,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record CreateOverlayInput(
        String name,
        String storeyLabel,
        List<String> fileIds,
        String referenceFileId,
        Integer expiryDays,
        Boolean generateQr
    ) {
    }

    record ExtendOverlayInput(
        Integer expiryDays,
        Boolean generateQr
    ) {
    }

    record UpdateMemberAlignmentInput(
        double dx,
        double dy,
        double dz,
        double yawDeg,
        double[] pivot,
        String method,
        Boolean resetToAuto
    ) {
    }

    record ReviewHandoffDto(
        String handoffToken,
        long expiresInSeconds
    ) {
    }

    record OverlayCandidateDto(
        String fileId,
        String name,
        String directoryPath,
        String versionLabel,
        long sizeBytes,
        String disciplineCode,
        String disciplineName,
        String storeyLabel,
        String lightweightState,
        boolean cosReady,
        Integer progressPercent,
        String stageMessage,
        Instant updatedAt
    ) {
    }

    record OverlayJobMemberStatusDto(
        String fileId,
        String name,
        String disciplineCode,
        String disciplineName,
        String lightweightState,
        int progressPercent,
        String stageMessage
    ) {
    }

    record OverlayJobDto(
        String jobHandle,
        String projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String status,
        int totalMemberCount,
        int readyMemberCount,
        int progressPercent,
        String stageMessage,
        String failureCode,
        String failureMessage,
        String overlayHandle,
        List<OverlayJobMemberStatusDto> members,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record OverlayJobSubmissionDto(
        String mode,
        OverlayDetailDto overlay,
        OverlayJobDto job
    ) {
    }
}
