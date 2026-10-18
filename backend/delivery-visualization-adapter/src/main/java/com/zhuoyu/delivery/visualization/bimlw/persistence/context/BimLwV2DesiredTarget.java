package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

public record BimLwV2DesiredTarget(
    String workerBuildId,
    String converterVersion,
    String configDigest,
    String providerVersion
) {

    public BimLwV2DesiredTarget(
        String workerBuildId,
        String converterVersion,
        String configDigest
    ) {
        this(workerBuildId, converterVersion, configDigest, null);
    }
}
