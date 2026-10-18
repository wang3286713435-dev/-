package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;

/** Builds a live authoritative ownership checkpoint for one remote attempt. */
@FunctionalInterface
public interface BimWorkerPublicationOwnershipProbeFactory {

    BimLwV2AttemptOwnershipProbe create(
        BimWorkerAttemptAccessPort.AuthorizedAttempt expectedAttempt
    );
}
