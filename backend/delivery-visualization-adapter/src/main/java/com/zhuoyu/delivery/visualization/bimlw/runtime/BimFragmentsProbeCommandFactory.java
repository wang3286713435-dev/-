package com.zhuoyu.delivery.visualization.bimlw.runtime;

@FunctionalInterface
public interface BimFragmentsProbeCommandFactory {
    BimFragmentsProbeCommand build(BimFragmentsProbeInvocation invocation);
}
