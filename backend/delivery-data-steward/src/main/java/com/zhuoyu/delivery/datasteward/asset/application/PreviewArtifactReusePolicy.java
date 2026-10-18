package com.zhuoyu.delivery.datasteward.asset.application;

import java.util.Objects;

final class PreviewArtifactReusePolicy {

    private PreviewArtifactReusePolicy() {
    }

    static boolean canReuse(
        Long artifactSourceObjectVersionId,
        Long activeSourceObjectVersionId,
        String previewStatus,
        String storageState,
        String generationStatus,
        String artifactChecksum,
        String activeChecksum
    ) {
        return artifactSourceObjectVersionId != null
            && Objects.equals(artifactSourceObjectVersionId, activeSourceObjectVersionId)
            && "AVAILABLE".equals(previewStatus)
            && "OBJECT_STORED".equals(storageState)
            && "COMPLETED".equals(generationStatus)
            && artifactChecksum != null
            && Objects.equals(artifactChecksum, activeChecksum);
    }
}
