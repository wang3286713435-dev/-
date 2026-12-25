package com.zhuoyu.delivery.visualization.bimlw.overlay;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BimOverlayStore {

    OverlayRecord insertOverlay(NewOverlay overlay, List<NewOverlayMember> members);

    Optional<OverlayRecord> findOverlayByHandle(long projectId, String overlayHandle);

    Optional<OverlayRecord> findOverlayByTokenHash(String tokenHash);

    List<OverlayRecord> listOverlaysByProject(long projectId, int limit);

    List<OverlayMemberRecord> listMembers(long overlayId);

    boolean updateMemberAlignment(
        long overlayId,
        String memberKey,
        String alignmentMode,
        String manualTransformJson,
        String updatedByLabel
    );

    boolean extendOverlay(
        long overlayId,
        long expectedRowVersion,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        long updatedBy
    );

    boolean archiveOverlay(long overlayId, long projectId, long updatedBy);

    void insertSession(long overlayId, String sessionTokenHash, Instant expiresAt);

    Optional<OverlaySessionRecord> findActiveSession(String sessionTokenHash, Instant now);

    void deleteExpiredSessions(Instant now);

    void insertViewpoint(OverlayViewpointRecord record);

    Optional<OverlayViewpointRecord> findViewpoint(long overlayId, String id);

    Optional<OverlayViewpointRecord> findViewpointByIdempotencyKey(
        long overlayId,
        String createdByUsername,
        String idempotencyKey
    );

    List<OverlayViewpointRecord> listViewpoints(
        long overlayId,
        String bindingDigest,
        boolean includeDeleted,
        int offset,
        int limit
    );

    int countActiveViewpoints(long overlayId);

    boolean softDeleteViewpoint(
        long overlayId,
        String id,
        long expectedVersion,
        String updatedByUsername,
        Instant deletedAt
    );

    record NewOverlay(
        String overlayHandle,
        long projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String shareHandle,
        String shareTokenHash,
        String viewerUrl,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        long createdBy
    ) {
    }

    record NewOverlayMember(
        String memberKey,
        long fileId,
        long revisionId,
        long modelId,
        long artifactSetId,
        String artifactSetDigest,
        String displayName,
        String disciplineCode,
        String disciplineName,
        String fileName,
        boolean isReference,
        boolean visibleDefault,
        int sortOrder,
        String alignmentMode,
        String autoTransformJson,
        String diagnosticJson
    ) {
    }

    record OverlayRecord(
        long id,
        String overlayHandle,
        long projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String status,
        String shareHandle,
        String shareTokenHash,
        String viewerUrl,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        long createdBy,
        long updatedBy,
        long rowVersion,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record OverlayMemberRecord(
        long id,
        long overlayId,
        String memberKey,
        long fileId,
        long revisionId,
        long modelId,
        long artifactSetId,
        String artifactSetDigest,
        String displayName,
        String disciplineCode,
        String disciplineName,
        String fileName,
        boolean isReference,
        boolean visibleDefault,
        int sortOrder,
        String alignmentMode,
        String autoTransformJson,
        String manualTransformJson,
        String diagnosticJson,
        String updatedByLabel,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record OverlaySessionRecord(
        long id,
        long overlayId,
        String sessionTokenHash,
        Instant expiresAt
    ) {
    }

    record OverlayViewpointRecord(
        String id,
        long overlayId,
        long projectId,
        String bindingDigest,
        String kind,
        String name,
        long version,
        String createdByUsername,
        String createdByDisplayName,
        String updatedByUsername,
        String bindingJson,
        String payloadJson,
        String idempotencyKey,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt
    ) {
    }
}
