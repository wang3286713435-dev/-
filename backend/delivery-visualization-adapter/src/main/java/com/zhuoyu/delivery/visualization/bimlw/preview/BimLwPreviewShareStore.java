package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BimLwPreviewShareStore {

    long resolveModelId(long projectId, String modelReference);

    long resolveRevisionId(
        long projectId,
        long modelId,
        String revisionReference
    );

    List<VersionRecord> listVersions(long projectId, long modelId);

    FixedReadyTarget requireFixedReady(
        long projectId,
        long modelId,
        long revisionId,
        ReadinessLevel minimum,
        boolean lock
    );

    Optional<ShareRecord> findActiveForUpdate(FixedReadyTarget target);

    Optional<ShareRecord> findActive(FixedReadyTarget target);

    Optional<ShareRecord> findByHandle(long projectId, String shareHandle);

    Optional<ShareRecord> findByTokenHash(String tokenHash);

    ShareRecord insertShare(
        FixedReadyTarget target,
        String shareHandle,
        String tokenHash,
        long createdBy,
        Instant expiresAt
    );

    ShareRecord extend(long shareId, long expectedRowVersion, Instant expiresAt);

    boolean revoke(
        long shareId,
        long expectedRowVersion,
        long revokedBy,
        String reason
    );

    void expire(long shareId);

    SessionRecord insertSession(long shareId, String sessionHash, Instant expiresAt);

    Optional<SessionBinding> findSession(String sessionHash);

    void touchSession(long sessionId);

    void invalidateSessions(long shareId, String status);

    ComponentRows pageComponents(
        long artifactSetId,
        String parentLocalId,
        String normalizedSearch,
        long afterRowId,
        int pageSize
    );

    Optional<ComponentRecord> findComponent(long artifactSetId, String componentRef);

    record VersionRecord(
        long modelId,
        String modelName,
        String sourceFormat,
        long revisionId,
        String versionLabel,
        boolean currentModelVersion,
        ReadinessLevel readiness,
        Instant readyAt,
        Long artifactSetId
    ) {
    }

    record FixedReadyTarget(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        long artifactSetId,
        String artifactSetDigest,
        String modelName,
        String versionLabel,
        String sourceFormat,
        ReadinessLevel readiness,
        Instant readyAt,
        long pointerEpoch
    ) {
    }

    record ShareRecord(
        long id,
        String shareHandle,
        String tokenHash,
        FixedReadyTarget target,
        String status,
        long createdBy,
        Instant expiresAt,
        Instant createdAt,
        long rowVersion
    ) {
    }

    record SessionRecord(long id, long shareId, Instant expiresAt) {
    }

    record SessionBinding(
        long sessionId,
        String sessionStatus,
        Instant sessionExpiresAt,
        ShareRecord share
    ) {
    }

    record ComponentRows(List<ComponentRecord> items, boolean hasMore, long total) {
    }

    record ComponentRecord(
        long rowId,
        String componentRef,
        String parentLocalId,
        String componentLocalId,
        String name,
        String category,
        String discipline,
        String floor,
        String externalId,
        Double minX,
        Double minY,
        Double minZ,
        Double maxX,
        Double maxY,
        Double maxZ,
        boolean hasChildren
    ) {
    }
}
