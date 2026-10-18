package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** One fixed, argv-only Docker invocation for an attempt-bound probe. */
record PortableDockerFragmentsProbeCommand(
    List<String> arguments,
    List<String> cleanupArguments,
    Path outputRoot,
    Path resultPath,
    String containerName,
    String attemptIdentityDigest,
    String expectedSha256,
    long expectedSizeBytes,
    String expectedWorkerBuildId,
    Duration timeout,
    long maximumCombinedLogBytes,
    BimLwV2AttemptOwnershipProbe ownershipProbe
) {
    PortableDockerFragmentsProbeCommand {
        arguments = List.copyOf(arguments);
        cleanupArguments = List.copyOf(cleanupArguments);
        if (arguments.isEmpty() || cleanupArguments.isEmpty()) {
            throw new IllegalArgumentException("docker argv must not be empty");
        }
        outputRoot = Objects.requireNonNull(outputRoot, "outputRoot")
            .toAbsolutePath()
            .normalize();
        resultPath = Objects.requireNonNull(resultPath, "resultPath")
            .toAbsolutePath()
            .normalize();
        containerName = Objects.requireNonNull(containerName, "containerName");
        attemptIdentityDigest = Objects.requireNonNull(
            attemptIdentityDigest,
            "attemptIdentityDigest"
        );
        expectedSha256 = Objects.requireNonNull(
            expectedSha256,
            "expectedSha256"
        );
        expectedWorkerBuildId = Objects.requireNonNull(
            expectedWorkerBuildId,
            "expectedWorkerBuildId"
        );
        timeout = Objects.requireNonNull(timeout, "timeout");
        ownershipProbe = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
        if (!resultPath.startsWith(outputRoot)) {
            throw new IllegalArgumentException("result must be inside output root");
        }
        if (!containerName.matches("zy-bim-frag-[0-9a-f]{24}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("container name is invalid");
        }
        if (!attemptIdentityDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("attempt digest is invalid");
        }
        if (!expectedSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("expected checksum is invalid");
        }
        if (expectedSizeBytes <= 0L) {
            throw new IllegalArgumentException("expected size must be positive");
        }
        if (!expectedWorkerBuildId.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("worker build id is invalid");
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (maximumCombinedLogBytes <= 0L) {
            throw new IllegalArgumentException("log limit must be positive");
        }
    }

    @Override
    public String toString() {
        return "PortableDockerFragmentsProbeCommand[arguments=<redacted>"
            + ", cleanupArguments=<redacted>, outputRoot=<redacted>"
            + ", resultPath=<redacted>, containerName=<redacted>"
            + ", attemptIdentityDigest=<redacted>"
            + ", expectedSha256=<redacted>, expectedSizeBytes="
            + expectedSizeBytes
            + ", expectedWorkerBuildId=<redacted>, timeout="
            + timeout
            + ", maximumCombinedLogBytes="
            + maximumCombinedLogBytes
            + ", ownershipProbe=<redacted>]";
    }
}
