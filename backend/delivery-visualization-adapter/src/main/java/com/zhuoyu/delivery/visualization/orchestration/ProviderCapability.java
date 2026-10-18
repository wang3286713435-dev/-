package com.zhuoyu.delivery.visualization.orchestration;

import java.util.List;

public record ProviderCapability(
    PreviewProviderId providerId,
    PreviewProviderRole role,
    ProviderImplementationState implementationState,
    List<String> supportedInputs,
    List<PreviewProfile> targetProfiles,
    boolean defaultForNewJobs,
    String description
) {
}
