package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import java.nio.file.Path;

/** Binds the restricted fragments probe to one materialized remote package. */
@FunctionalInterface
public interface BimWorkerPublicationFragmentsProbeFactory {

    BimArtifactSemanticValidator.FragmentsProbe create(
        Path packageRoot,
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    );
}
