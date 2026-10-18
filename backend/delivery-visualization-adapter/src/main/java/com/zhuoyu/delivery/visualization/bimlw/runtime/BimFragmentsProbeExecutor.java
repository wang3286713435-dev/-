package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResult;

@FunctionalInterface
public interface BimFragmentsProbeExecutor {
    BimFragmentsProbeResult probe(BimFragmentsProbeInvocation invocation);
}
