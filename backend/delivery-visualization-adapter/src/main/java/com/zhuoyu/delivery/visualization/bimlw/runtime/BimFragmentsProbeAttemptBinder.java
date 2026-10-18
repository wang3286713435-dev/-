package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import java.nio.file.Path;

/** Binds the semantic probe to one durable attempt recovery identity. */
public interface BimFragmentsProbeAttemptBinder {

    BimArtifactSemanticValidator.FragmentsProbe bind(
        Path attemptRoot,
        BimLwV2ContainerExecutionScope executionScope,
        BimLwRestrictedContainerOwnershipProbe ownershipProbe
    );
}
