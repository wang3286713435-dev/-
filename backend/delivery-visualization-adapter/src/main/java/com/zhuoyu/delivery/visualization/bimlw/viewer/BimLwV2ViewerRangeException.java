package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class BimLwV2ViewerRangeException extends BusinessException {

    private final long totalLength;

    public BimLwV2ViewerRangeException(long totalLength) {
        super(
            "BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE",
            "轻量化产物分段范围无效",
            HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE
        );
        this.totalLength = totalLength;
    }

    public long totalLength() {
        return totalLength;
    }
}
