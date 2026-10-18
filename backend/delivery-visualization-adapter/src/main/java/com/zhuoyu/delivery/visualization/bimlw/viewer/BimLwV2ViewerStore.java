package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import java.time.Instant;
import java.util.List;

public interface BimLwV2ViewerStore {

    ReadyTarget requireReady(long projectId, long modelId, long revisionId);

    ReadyTarget peekReady(long projectId, long modelId, long revisionId);

    List<ReadyModelRecord> listReadyModels(
        long projectId,
        long afterModelId,
        int limit
    );

    long countReadyModels(long projectId);

    List<ArtifactRecord> listArtifacts(long artifactSetId);

    ComponentProjectionPage listComponents(
        long artifactSetId,
        long afterRowId,
        int pageSize,
        String normalizedSearch
    );

    void createLaunch(LaunchRecord launch);

    SessionRecord consumeLaunch(
        String launchCodeHash,
        long userId,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now,
        String sessionHandleHash,
        Instant sessionExpiresAt
    );

    SessionRecord requireSession(
        String sessionHandleHash,
        long userId,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now
    );

    SessionRecord requireSessionByHandle(
        String sessionHandleHash,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now
    );

    record ReadyTarget(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        long artifactSetId,
        String artifactSetDigest,
        long pointerEpoch
    ) {
    }

    record ReadyModelRecord(
        long modelId,
        long revisionId,
        String modelName,
        String revisionLabel,
        String originalName,
        long componentCount,
        String artifactSetDigest,
        Instant readyAt
    ) {
    }

    record ArtifactRecord(
        long storageObjectId,
        String storageObjectVersionId,
        ViewerArtifactCode artifactCode,
        String contentType,
        long sizeBytes,
        String checksum
    ) {
    }

    record ComponentProjectionPage(
        String projectionVersion,
        List<ComponentProjectionRow> rows,
        boolean hasMore,
        long total
    ) {
    }

    record ComponentProjectionRow(
        long rowId,
        String componentLocalId,
        String sourceStableId,
        String componentName,
        String componentCategory,
        String componentType,
        String floorName,
        String mappingStatus,
        String componentUuid,
        String componentLocalCode
    ) {
    }

    record LaunchRecord(
        String launchCodeHash,
        long userId,
        long accountAuthVersion,
        BimLwV2ViewerSurface surface,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        long artifactSetId,
        String artifactSetDigest,
        long pointerEpoch,
        Instant expiresAt
    ) {
    }

    record SessionRecord(
        long id,
        long userId,
        long accountAuthVersion,
        BimLwV2ViewerSurface surface,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        long artifactSetId,
        String artifactSetDigest,
        long pointerEpoch,
        Instant expiresAt
    ) {
    }
}
