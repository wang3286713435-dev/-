package com.zhuoyu.delivery.visualization.orchestration;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import org.springframework.core.io.Resource;

public final class NativePreviewDtos {

    private NativePreviewDtos() {
    }

    public record ConversionJobCreateRequest(
        @NotNull(message = "必须明确确认准备预览")
        Boolean confirmed,
        PreviewProfile previewProfile,
        PreviewProviderId provider
    ) {
    }

    public record ConversionJobRetryRequest(
        @NotNull(message = "必须明确确认重试")
        Boolean confirmed
    ) {
    }

    public record NativePreviewArtifactResponse(
        Long artifactId,
        String artifactType,
        String provider,
        String previewProfile,
        String status,
        String contentType,
        Long sizeBytes,
        Instant verifiedAt
    ) {
    }

    public record ConversionAttemptResponse(
        Long attemptId,
        Integer attemptNo,
        String provider,
        String status,
        Instant startedAt,
        Instant completedAt,
        Long durationMs,
        String failureCode,
        String failureMessage
    ) {
    }

    public record ConversionJobResponse(
        Long jobId,
        Long projectId,
        Long fileId,
        String assetUuid,
        String fileName,
        String sourceExtension,
        Long sourceObjectVersionId,
        String previewProfile,
        String selectedProvider,
        String status,
        Integer progressPercent,
        Integer attemptCount,
        Integer maxAttempts,
        boolean reused,
        String statusLabel,
        String message,
        String lastErrorCode,
        String lastErrorMessage,
        NativePreviewArtifactResponse artifact,
        NativePreviewArtifactResponse thumbnailArtifact,
        List<NativePreviewArtifactResponse> artifacts,
        List<ConversionAttemptResponse> attempts,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    public record ArtifactViewerTicketResponse(
        Long ticketId,
        Long projectId,
        Long fileId,
        Long artifactId,
        Long conversionJobId,
        String action,
        String ticket,
        String traceId,
        Instant expiresAt,
        String accessUrl,
        String launchUrl,
        String previewProfile,
        String statusLabel,
        String message
    ) {
    }

    public record ArtifactContent(
        Resource resource,
        String contentType,
        Long contentLength,
        String fileName,
        String traceId
    ) {
    }
}
