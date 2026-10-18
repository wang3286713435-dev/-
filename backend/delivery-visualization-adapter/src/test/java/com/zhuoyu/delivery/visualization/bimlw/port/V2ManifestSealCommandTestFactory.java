package com.zhuoyu.delivery.visualization.bimlw.port;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;

/** Test-only access to the package-owned seal command constructor. */
public final class V2ManifestSealCommandTestFactory {

    private V2ManifestSealCommandTestFactory() {
    }

    public static ArtifactStorePort.V2ManifestSealCommand create(
        ArtifactStorePort.V2PayloadStageResult staged,
        BimArtifactManifestV2 manifest
    ) {
        return new ArtifactStorePort.V2ManifestSealCommand(
            staged.batchHandle(),
            staged.attemptHandle(),
            staged.idempotencyKey(),
            staged,
            manifest,
            manifest.artifactSetDigest()
        );
    }
}
