package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Immutable argv-only command contract; never render it through a shell. */
public record BimFragmentsProbeCommand(
    List<String> arguments,
    List<String> cleanupArguments,
    Path resultPath,
    String expectedSha256,
    long expectedSizeBytes,
    String expectedWorkerBuildId,
    BimLwRestrictedContainerCommand restrictedCommand,
    BimLwRestrictedContainerOwnershipProbe ownershipProbe
) {
    public BimFragmentsProbeCommand {
        arguments = List.copyOf(arguments);
        cleanupArguments = List.copyOf(cleanupArguments);
        if (arguments.isEmpty() || cleanupArguments.isEmpty()) {
            throw new IllegalArgumentException("probe commands must not be empty");
        }
        resultPath = Objects.requireNonNull(resultPath, "resultPath");
        expectedSha256 = Objects.requireNonNull(expectedSha256, "expectedSha256");
        expectedWorkerBuildId = Objects.requireNonNull(
            expectedWorkerBuildId,
            "expectedWorkerBuildId"
        );
        ownershipProbe = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
    }

    public BimFragmentsProbeCommand(
        List<String> arguments,
        List<String> cleanupArguments,
        Path resultPath,
        String expectedSha256,
        long expectedSizeBytes,
        String expectedWorkerBuildId
    ) {
        this(
            arguments,
            cleanupArguments,
            resultPath,
            expectedSha256,
            expectedSizeBytes,
            expectedWorkerBuildId,
            null,
            () -> false
        );
    }

    @Override
    public String toString() {
        return "BimFragmentsProbeCommand[arguments=<redacted>"
            + ", cleanupArguments=<redacted>, resultPath=<redacted>"
            + ", expectedSha256=<redacted>"
            + ", expectedSizeBytes=" + expectedSizeBytes
            + ", expectedWorkerBuildId=<redacted>"
            + ", restrictedCommand=<redacted>, ownershipProbe=<redacted>]";
    }
}
