package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeAttemptBinder;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeExecutor;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeInvocation;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwRestrictedContainerOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntimeException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Adapts the restricted runtime to the frozen semantic probe port. */
public final class RestrictedFragmentsProbeAdapter
    implements BimArtifactSemanticValidator.FragmentsProbe,
        BimFragmentsProbeAttemptBinder {

    private final BimFragmentsProbeExecutor executor;
    private final Path attemptRoot;
    private final BimLwV2ContainerExecutionScope executionScope;
    private final BimLwRestrictedContainerOwnershipProbe ownershipProbe;

    public RestrictedFragmentsProbeAdapter(
        BimFragmentsProbeExecutor executor,
        Path workRoot
    ) {
        this(executor, null, null, null);
        Objects.requireNonNull(workRoot, "workRoot");
    }

    private RestrictedFragmentsProbeAdapter(
        BimFragmentsProbeExecutor executor,
        Path attemptRoot,
        BimLwV2ContainerExecutionScope executionScope,
        BimLwRestrictedContainerOwnershipProbe ownershipProbe
    ) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.attemptRoot = attemptRoot;
        this.executionScope = executionScope;
        this.ownershipProbe = ownershipProbe;
    }

    @Override
    public BimArtifactSemanticValidator.FragmentsProbe bind(
        Path attemptRoot,
        BimLwV2ContainerExecutionScope executionScope,
        BimLwRestrictedContainerOwnershipProbe ownershipProbe
    ) {
        return new RestrictedFragmentsProbeAdapter(
            executor,
            Objects.requireNonNull(attemptRoot, "attemptRoot")
                .toAbsolutePath().normalize(),
            Objects.requireNonNull(executionScope, "executionScope"),
            Objects.requireNonNull(ownershipProbe, "ownershipProbe")
        );
    }

    @Override
    public BimArtifactSemanticValidator.FragmentsProbeResult inspect(
        BimArtifactSemanticValidator.FragmentsSnapshot snapshot
    ) {
        try {
            if (
                attemptRoot == null
                    || executionScope == null
                    || ownershipProbe == null
            ) {
                throw runtimeFailure();
            }
            Path root = attemptRoot.toRealPath();
            Path snapshotPath = snapshot.path().toAbsolutePath();
            Path stableSnapshot = snapshotPath.toRealPath();
            Path inputRoot = stableSnapshot.getParent();
            if (
                inputRoot == null
                    || !stableSnapshot.startsWith(root)
                    || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw runtimeFailure();
            }
            Path outputDirectory = Files.createDirectory(
                root.resolve("output/fragments-probe-stage")
            );
            hardenDirectoryPermissions(outputDirectory);
            BimFragmentsProbeResult result = executor.probe(
                new BimFragmentsProbeInvocation(
                    root,
                    inputRoot,
                    stableSnapshot,
                    outputDirectory,
                    snapshot.checksum(),
                    snapshot.sizeBytes(),
                    executionScope,
                    ownershipProbe
                )
            );
            Set<BimArtifactSemanticValidator.ComponentIdentity> components =
                result.components().stream()
                    .map(component ->
                        new BimArtifactSemanticValidator.ComponentIdentity(
                            component.localId(),
                            component.sourceStableId(),
                            component.ifcClass()
                        )
                    )
                    .collect(Collectors.toUnmodifiableSet());
            return new BimArtifactSemanticValidator.FragmentsProbeResult(
                components,
                result.triangleCount(),
                new BimArtifactSemanticValidator.Bounds(
                    vector(result.bounds().minimum()),
                    vector(result.bounds().maximum())
                ),
                result.inputSha256(),
                result.inputSizeBytes(),
                Map.of(
                    "probeSchemaVersion",
                    result.schemaVersion(),
                    "workerBuildId",
                    result.workerBuildId(),
                    "safeMetadataSchemaVersion",
                    "bim-lw-safe-metadata-evidence/1",
                    "safeMetadataScanned",
                    Boolean.toString(result.safeMetadataEvidence())
                )
            );
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw runtimeFailure();
        }
    }

    private static BimArtifactSemanticValidator.Vector3 vector(
        BimFragmentsProbeResult.Vector3 value
    ) {
        return new BimArtifactSemanticValidator.Vector3(
            value.x(),
            value.y(),
            value.z()
        );
    }

    private static void hardenDirectoryPermissions(Path directory) {
        try {
            Files.setPosixFilePermissions(
                directory,
                Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
                )
            );
        } catch (UnsupportedOperationException ignored) {
            // Windows/non-POSIX: the directory remains random and process-private.
        } catch (IOException ignored) {
            throw runtimeFailure();
        }
    }

    private static BimFragmentsProbeRuntimeException runtimeFailure() {
        return new BimFragmentsProbeRuntimeException(
            "BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID"
        );
    }
}
