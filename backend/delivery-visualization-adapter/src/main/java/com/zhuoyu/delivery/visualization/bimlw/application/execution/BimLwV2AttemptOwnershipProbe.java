package com.zhuoyu.delivery.visualization.bimlw.application.execution;

/** A fail-closed checkpoint shared by source transfer, runtime, and publication. */
@FunctionalInterface
public interface BimLwV2AttemptOwnershipProbe {

    void assertOwned();
}
