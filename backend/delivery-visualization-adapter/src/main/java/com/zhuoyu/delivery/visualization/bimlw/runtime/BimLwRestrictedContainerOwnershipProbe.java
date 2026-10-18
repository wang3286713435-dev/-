package com.zhuoyu.delivery.visualization.bimlw.runtime;

/** Non-identifying heartbeat/lease check executed while the worker is running. */
@FunctionalInterface
public interface BimLwRestrictedContainerOwnershipProbe {
    boolean stillOwned();
}
