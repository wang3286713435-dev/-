package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.util.Objects;

/** Bounded stdout plus the exact immutable worker identity used for the run. */
public record BimLwRestrictedContainerProcessOutput(
    BimLwRestrictedContainerStage stage,
    byte[] stdout,
    String containerName,
    BimLwRestrictedWorkerIdentity workerIdentity
) {
    public BimLwRestrictedContainerProcessOutput {
        stage = Objects.requireNonNull(stage, "stage");
        stdout = stdout == null ? new byte[0] : stdout.clone();
        containerName = Objects.requireNonNull(containerName, "containerName");
        workerIdentity = Objects.requireNonNull(
            workerIdentity,
            "workerIdentity"
        );
    }

    @Override
    public byte[] stdout() {
        return stdout.clone();
    }
}
