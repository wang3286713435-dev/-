package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeInvocation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RestrictedFragmentsProbeAdapterTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void mapsTheExactSnapshotAndStorageNeutralProbeEvidence() throws Exception {
        Path attemptRoot = Files.createDirectory(temporaryDirectory.resolve("attempt"));
        Path snapshotRoot = Files.createDirectories(
            attemptRoot.resolve("output/fragments-candidate-stage/candidate-package")
        );
        Path snapshot = snapshotRoot.resolve("model.frag");
        Files.write(snapshot, new byte[] {1, 2, 3});
        Path workRoot = Files.createDirectory(temporaryDirectory.resolve("work"));
        AtomicReference<BimFragmentsProbeInvocation> invocation =
            new AtomicReference<>();
        RestrictedFragmentsProbeAdapter adapter = new RestrictedFragmentsProbeAdapter(
            request -> {
                invocation.set(request);
                assertThat(Files.isDirectory(request.outputRoot())).isTrue();
                return result();
            },
            workRoot
        );

        BimArtifactSemanticValidator.FragmentsProbe bound = adapter.bind(
            attemptRoot,
            new BimLwV2ContainerExecutionScope(
                "attempt-1",
                "sha256:" + "8".repeat(64),
                "sha256:" + "9".repeat(64)
            ),
            () -> true
        );
        BimArtifactSemanticValidator.FragmentsProbeResult result = bound.inspect(
            new BimArtifactSemanticValidator.FragmentsSnapshot(
                snapshot,
                "a".repeat(64),
                3L
            )
        );

        assertThat(invocation.get().snapshotPath()).isEqualTo(snapshot.toRealPath());
        assertThat(invocation.get().expectedSha256()).isEqualTo("a".repeat(64));
        assertThat(invocation.get().expectedSizeBytes()).isEqualTo(3L);
        assertThat(invocation.get().attemptRoot()).isEqualTo(
            attemptRoot.toRealPath()
        );
        assertThat(invocation.get().outputRoot())
            .isEqualTo(
                attemptRoot.toRealPath()
                    .resolve("output/fragments-probe-stage")
            );
        assertThat(invocation.get().outputRoot()).isDirectory();
        assertThat(invocation.get().ownershipProbe().stillOwned()).isTrue();
        assertThat(result.readChecksum()).isEqualTo("a".repeat(64));
        assertThat(result.readSizeBytes()).isEqualTo(3L);
        assertThat(result.components()).containsExactly(
            new BimArtifactSemanticValidator.ComponentIdentity(
                16L,
                "GUID-A",
                "IfcWall"
            )
        );
        assertThat(result.triangleCount()).isEqualTo(12L);
        assertThat(result.bounds().minimum())
            .isEqualTo(new BimArtifactSemanticValidator.Vector3(0, 0, 0));
        assertThat(result.bounds().maximum())
            .isEqualTo(new BimArtifactSemanticValidator.Vector3(1, 1, 1));
        assertThat(result.metadata()).containsExactlyInAnyOrderEntriesOf(
            java.util.Map.of(
                "probeSchemaVersion",
                "bim-lw-fragments-probe/1",
                "workerBuildId",
                "sha256:" + "b".repeat(64),
                "safeMetadataSchemaVersion",
                "bim-lw-safe-metadata-evidence/1",
                "safeMetadataScanned",
                "true"
            )
        );
    }

    private static BimFragmentsProbeResult result() {
        return new BimFragmentsProbeResult(
            "bim-lw-fragments-probe/1",
            "sha256:" + "b".repeat(64),
            "a".repeat(64),
            3L,
            true,
            List.of(
                new BimFragmentsProbeResult.ComponentIdentity(
                    16L,
                    "GUID-A",
                    "IfcWall"
                )
            ),
            12L,
            new BimFragmentsProbeResult.Bounds(
                new BimFragmentsProbeResult.Vector3(0, 0, 0),
                new BimFragmentsProbeResult.Vector3(1, 1, 1)
            )
        );
    }
}
