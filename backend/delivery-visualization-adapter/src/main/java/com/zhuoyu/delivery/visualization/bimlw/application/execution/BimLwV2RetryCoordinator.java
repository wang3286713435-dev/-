package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryResult;
import java.util.Objects;

/** Coordinates one independently scheduled, bounded retry requeue pass. */
public final class BimLwV2RetryCoordinator {

    private final BimLwV2RetryRequeuePort retries;
    private final RetryRequest request;

    public BimLwV2RetryCoordinator(
        BimLwV2RetryRequeuePort retries,
        RetryRequest request
    ) {
        this.retries = Objects.requireNonNull(retries, "retries");
        this.request = Objects.requireNonNull(request, "request");
    }

    public RetryResult tick() {
        return Objects.requireNonNull(
            retries.requeueDue(request),
            "BIM-LW retry result"
        );
    }
}
