package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.file.Path;
import java.util.Objects;

/** One storage-neutral request to inspect a platform-materialized .frag snapshot. */
public record BimFragmentsProbeInvocation(
    Path attemptRoot,
    Path inputRoot,
    Path snapshotPath,
    Path outputRoot,
    String expectedSha256,
    long expectedSizeBytes,
    BimLwV2ContainerExecutionScope executionScope,
    BimLwRestrictedContainerOwnershipProbe ownershipProbe
) {
    public BimFragmentsProbeInvocation {
        attemptRoot = Objects.requireNonNull(attemptRoot, "attemptRoot");
        inputRoot = Objects.requireNonNull(inputRoot, "inputRoot");
        snapshotPath = Objects.requireNonNull(snapshotPath, "snapshotPath");
        outputRoot = Objects.requireNonNull(outputRoot, "outputRoot");
        expectedSha256 = Objects.requireNonNull(expectedSha256, "expectedSha256");
        executionScope = Objects.requireNonNull(
            executionScope,
            "executionScope"
        );
        ownershipProbe = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
    }

    @Override
    public String toString() {
        return "BimFragmentsProbeInvocation[attemptRoot=<redacted>"
            + ", inputRoot=<redacted>, snapshotPath=<redacted>"
            + ", outputRoot=<redacted>, expectedSha256=<redacted>"
            + ", expectedSizeBytes=" + expectedSizeBytes
            + ", executionScope=<redacted>, ownershipProbe=<redacted>]";
    }
}
