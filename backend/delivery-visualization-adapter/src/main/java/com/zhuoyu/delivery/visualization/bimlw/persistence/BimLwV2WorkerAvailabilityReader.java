package com.zhuoyu.delivery.visualization.bimlw.persistence;

/** Read-only truth about whether a remote IFC worker has a recent heartbeat. */
public interface BimLwV2WorkerAvailabilityReader {

    boolean hasHealthyIfcWorker();
}
