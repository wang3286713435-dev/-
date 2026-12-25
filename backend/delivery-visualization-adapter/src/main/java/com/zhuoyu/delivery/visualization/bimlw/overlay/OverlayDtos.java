package com.zhuoyu.delivery.visualization.bimlw.overlay;

import java.time.Instant;
import java.util.List;

public final class OverlayDtos {

    private OverlayDtos() {
    }

    public static final String MODE_AUTO_SHARED_COORDS = "AUTO_SHARED_COORDS";
    public static final String MODE_AUTO_BUILDING_FRAME = "AUTO_BUILDING_FRAME";
    public static final String MODE_NEEDS_MANUAL_ALIGNMENT = "NEEDS_MANUAL_ALIGNMENT";
    public static final String MODE_MANUAL_ALIGNED = "MANUAL_ALIGNED";

    public record MemberAlignmentTransform(
        double dx,
        double dy,
        double dz,
        double yawDeg,
        double[] pivot,
        String method,
        String updatedBy,
        Instant updatedAt
    ) {
        public static MemberAlignmentTransform identity(String method) {
            return new MemberAlignmentTransform(0d, 0d, 0d, 0d, new double[]{0d, 0d, 0d}, method, null, null);
        }
    }

    public record AlignmentDiagnostic(
        String strategy,
        String reasonCode,
        String message,
        Double estimatedDistanceMeters,
        Double storeyElevationDeltaMeters,
        double[] suggestedBringNearOffset
    ) {
    }

    public record OverlayMemberDto(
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
        MemberAlignmentTransform autoTransform,
        MemberAlignmentTransform manualTransform,
        MemberAlignmentTransform effectiveTransform,
        AlignmentDiagnostic diagnostic,
        String updatedByLabel
    ) {
    }

    public record OverlaySummary(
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

    public record OverlayDetail(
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

    public record CreateOverlayRequest(
        String name,
        String storeyLabel,
        List<String> fileIds,
        String referenceFileId,
        Integer expiryDays,
        Boolean generateQr
    ) {
    }

    public record UpdateMemberAlignmentRequest(
        double dx,
        double dy,
        double dz,
        double yawDeg,
        double[] pivot,
        String method,
        Boolean resetToAuto
    ) {
    }

    public record ExtendOverlayRequest(
        Integer expiryDays,
        Boolean generateQr
    ) {
    }

    public record PublicOverlayArtifactDto(
        String resourceHandle,
        String artifactCode,
        String contentType,
        long sizeBytes,
        String checksum,
        String directUrl
    ) {
        public PublicOverlayArtifactDto(
            String resourceHandle,
            String artifactCode,
            String contentType,
            long sizeBytes,
            String checksum
        ) {
            this(resourceHandle, artifactCode, contentType, sizeBytes, checksum, null);
        }
    }

    public record PublicOverlayGeometryUnitDto(
        String evidence,
        String symbol,
        double metersPerUnit,
        String fragmentSha256
    ) {
    }

    public record PublicOverlayMemberDto(
        String key,
        String name,
        String discipline,
        String disciplineCode,
        String fileName,
        String modelId,
        String revisionId,
        String sourceSha256,
        boolean isReference,
        boolean visibleDefault,
        String alignmentMode,
        MemberAlignmentTransform alignmentTransform,
        MemberAlignmentTransform autoTransform,
        AlignmentDiagnostic diagnostic,
        PublicOverlayGeometryUnitDto geometryUnit,
        List<PublicOverlayArtifactDto> artifacts
    ) {
    }

    public record PublicOverlayManifestDto(
        String mode,
        String projectId,
        String overlayHandle,
        String shareHandle,
        String modelName,
        String versionLabel,
        Instant expiresAt,
        Instant serverNow,
        String coordinateSystemKey,
        List<PublicOverlayMemberDto> members
    ) {
    }
}
