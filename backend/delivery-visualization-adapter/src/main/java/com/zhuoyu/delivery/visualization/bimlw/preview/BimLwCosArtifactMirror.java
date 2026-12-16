package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;

public interface BimLwCosArtifactMirror {

    Optional<String> resolveCosObjectRef(
        long projectId,
        String artifactSetDigest,
        ViewerArtifactCode artifactCode
    );

    Optional<StorageService.StoredRangeResource> openRange(
        String providerObjectRef,
        String fallbackContentType,
        long expectedTotalLength,
        long offset,
        long length
    );

    Optional<BimLwV2ViewerAccessService.ArtifactProbe> probe(
        String providerObjectRef,
        String fallbackContentType,
        long expectedTotalLength
    );

    Optional<URI> signGet(String providerObjectRef, Duration timeToLive);
}
