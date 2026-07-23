package com.zhuoyu.delivery.shared.contract.collaboration;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class CollaborationBimDtos {

    private CollaborationBimDtos() {
    }

    public record FileSummary(
        Long fileId,
        String originalName,
        String fileKind,
        String mimeType,
        long sizeBytes,
        Long currentRevisionId
    ) {
    }

    public record ModelSummary(
        Long modelId,
        String modelName,
        Long sectionNodeId,
        Long currentReadyRevisionId,
        Long latestUploadedRevisionId,
        boolean archived
    ) {
    }

    public record ModelRevision(
        Long revisionId,
        int revisionNo,
        String versionLabel,
        String originalName,
        long sizeBytes,
        String remark,
        String status,
        String failureCode,
        String failureMessage,
        Long uploadedBy,
        String uploadedByName,
        Instant uploadedAt,
        Instant processedAt
    ) {
    }

    public record PrepareModelUploadRequest(
        String idempotencyKey,
        String modelName,
        Long sectionNodeId,
        String remark,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum
    ) {
    }

    public record PreparedModelUpload(
        String uploadSessionId,
        String uploadTicket,
        String uploadUrl,
        Instant expiresAt,
        long maxBytes,
        List<String> allowedContentTypes
    ) {
    }

    public record ModelUpload(
        String uploadSessionId,
        String status,
        Long modelId,
        Long revisionId,
        Instant expiresAt
    ) {
    }

    public record FinalizedModelUpload(Long modelId, Long revisionId) {
    }

    public record AssetAccessTicket(String handle, Instant expiresAt) {
    }

    public record ViewerAccessTicket(
        String handle,
        Long revisionId,
        Long viewerTaskId,
        Instant expiresAt
    ) {
    }

    public record AddModelRevisionNoteRequest(String content) {
    }

    public record UpdateModelEngineeringNodeRequest(Long sectionNodeId, String reason) {
    }

    public record EngineeringTreeNode(
        Long id,
        Long parentId,
        String code,
        String name,
        String pathLabel,
        List<EngineeringTreeNode> children
    ) {
    }

    public record ProjectBusinessProfile(
        Long projectId,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal budgetAmount,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal contractAmount,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal receivedAmount,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal outstandingAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        String contractClientName,
        BigDecimal projectProgressPercent,
        LocalDate plannedDeliveryDate,
        String businessRemark,
        long rowVersion
    ) {
    }

    public record UpdateProjectBusinessProfileRequest(
        long expectedVersion,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal budgetAmount,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal contractAmount,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal receivedAmount,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        String contractClientName,
        BigDecimal projectProgressPercent,
        LocalDate plannedDeliveryDate,
        String businessRemark
    ) {
    }
}
