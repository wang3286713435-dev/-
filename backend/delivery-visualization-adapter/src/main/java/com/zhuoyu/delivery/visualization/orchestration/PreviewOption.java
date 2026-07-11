package com.zhuoyu.delivery.visualization.orchestration;

import java.util.List;

public record PreviewOption(
    PreviewProfile profile,
    PreviewOptionAvailability availability,
    boolean recommended,
    List<PreviewProviderId> pipelineProviders,
    PreviewProfile fallbackProfile,
    boolean componentDataExpected,
    String reason
) {
}
