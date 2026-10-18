package com.zhuoyu.delivery.collaboration.modelupload.domain;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import java.time.Instant;

public record ModelUploadSession(
    String id,
    Long projectId,
    Long modelId,
    Long memberId,
    Long userId,
    long memberAuthVersion,
    Long workspaceSessionId,
    String idempotencyKey,
    String requestDigest,
    String modelName,
    Long sectionNodeId,
    String remark,
    String declaredName,
    String declaredContentType,
    long declaredSizeBytes,
    String clientChecksum,
    String uploadTicketHash,
    Instant uploadTicketExpiresAt,
    Long stagingObjectId,
    Status status,
    Instant expiresAt,
    Instant uploadedAt,
    Instant finalizedAt,
    Instant abortedAt
) {

    private static final ProjectPermission BIM_CREATE =
        new ProjectPermission("BIM", "CREATE", DataScope.PROJECT);
    private static final ProjectPermission BIM_UPLOAD_VERSION =
        new ProjectPermission("BIM", "UPLOAD_VERSION", DataScope.PROJECT);

    public ProjectPermission requiredPermission() {
        return modelId == null ? BIM_CREATE : BIM_UPLOAD_VERSION;
    }

    public enum Status {
        PREPARED,
        UPLOADED,
        FINALIZED,
        ABORTED,
        EXPIRED
    }
}
