package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

public record BimLwV2AttemptContext(
    long attemptId,
    long jobId,
    int attemptNo,
    long leaseEpoch,
    String fencingToken,
    long projectId,
    long modelId,
    long fileId,
    String canonicalAssetUuid,
    long revisionId,
    long sourceRevisionObjectId,
    long sourceObjectVersionId,
    long sourceStorageObjectId,
    String sourcePhysicalObjectVersionId,
    String sourceChecksum,
    long sourceSizeBytes,
    String sourceMimeType,
    String desiredProfile,
    String packageSchemaVersion,
    String providerId,
    BimLwV2DesiredTarget desiredTarget
) {

    @Override
    public String toString() {
        return "BimLwV2AttemptContext[attemptId=" + attemptId
            + ", jobId=" + jobId
            + ", attemptNo=" + attemptNo
            + ", leaseEpoch=" + leaseEpoch
            + ", fencingToken=<redacted>"
            + ", projectId=" + projectId
            + ", modelId=" + modelId
            + ", fileId=" + fileId
            + ", canonicalAssetUuid=" + canonicalAssetUuid
            + ", revisionId=" + revisionId
            + ", sourceRevisionObjectId=" + sourceRevisionObjectId
            + ", sourceObjectVersionId=" + sourceObjectVersionId
            + ", sourceStorageObjectId=" + sourceStorageObjectId
            + ", sourcePhysicalObjectVersionId=<redacted>"
            + ", sourceChecksum=" + sourceChecksum
            + ", sourceSizeBytes=" + sourceSizeBytes
            + ", sourceMimeType=" + sourceMimeType
            + ", desiredProfile=" + desiredProfile
            + ", packageSchemaVersion=" + packageSchemaVersion
            + ", providerId=" + providerId
            + ", desiredTarget=" + desiredTarget + "]";
    }
}
