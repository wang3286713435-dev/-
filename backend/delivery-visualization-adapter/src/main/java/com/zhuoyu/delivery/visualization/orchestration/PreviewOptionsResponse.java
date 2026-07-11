package com.zhuoyu.delivery.visualization.orchestration;

import java.util.List;

public record PreviewOptionsResponse(
    Long projectId,
    Long fileId,
    String sourceExtension,
    List<PreviewOption> options
) {
}
