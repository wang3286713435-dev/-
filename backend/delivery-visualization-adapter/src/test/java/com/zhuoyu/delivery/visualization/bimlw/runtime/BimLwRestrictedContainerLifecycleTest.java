package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwRestrictedContainerLifecycleTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void bindsContainerNameAndLabelsToTheRedactedLaunchNonce()
        throws Exception {
        String cleanupMarker = "f".repeat(64);
        Path marker = temporaryDirectory.resolve(".bim-lw-cleanup");
        Files.writeString(marker, cleanupMarker, StandardCharsets.US_ASCII);
        Files.setPosixFilePermissions(
            marker,
            PosixFilePermissions.fromString("r--------")
        );
        String firstFence = "a".repeat(64);
        String nextFence = "b".repeat(64);
        String leaseOwner = "worker-owner-secret";
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source = source();
        BimLwV2ContainerExecutionScope firstScope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                firstFence,
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextScope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                nextFence,
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextEpochScope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                8L,
                firstFence,
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextOwnerScope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                firstFence,
                "replacement-owner-secret",
                source
            );

        BimLwRestrictedContainerLifecycle first = lifecycle(firstScope);
        BimLwRestrictedContainerLifecycle next = lifecycle(nextScope);
        BimLwRestrictedContainerLifecycle nextEpoch = lifecycle(
            nextEpochScope
        );
        BimLwRestrictedContainerLifecycle nextOwner = lifecycle(
            nextOwnerScope
        );
        List<BimLwRestrictedContainerLifecycle> lifecycles = List.of(
            first,
            next,
            nextEpoch,
            nextOwner
        );

        assertThat(lifecycles)
            .extracting(BimLwRestrictedContainerLifecycle::containerName)
            .doesNotHaveDuplicates();
        assertThat(lifecycles)
            .extracting(BimLwRestrictedContainerLifecycle::executionHash)
            .doesNotHaveDuplicates();
        assertThat(lifecycles)
            .extracting(item -> item.expectedLabels().get(
                BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL
            ))
            .doesNotHaveDuplicates();
        assertThat(first.launchNonce()).isEqualTo(firstScope.launchNonce());
        assertThat(first.expectedLabels())
            .containsEntry(
                BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL,
                firstScope.launchNonce()
            )
            .containsEntry(
                BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL,
                "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        cleanupMarker.getBytes(StandardCharsets.US_ASCII)
                    )
                )
            );
        assertThat(first.labelArguments())
            .contains(
                "--label="
                    + BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL
                    + "="
                    + firstScope.launchNonce()
            );
        String renderedIdentities = lifecycles.stream()
            .map(item -> item.containerName()
                + item.expectedLabels()
                + item.labelArguments())
            .collect(java.util.stream.Collectors.joining());
        assertThat(renderedIdentities).doesNotContain(
            firstFence,
            nextFence,
            leaseOwner,
            "replacement-owner-secret"
        );
    }

    private BimLwRestrictedContainerLifecycle lifecycle(
        BimLwV2ContainerExecutionScope scope
    ) {
        return BimLwRestrictedContainerLifecycle.create(
            Path.of("/usr/bin/podman"),
            BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
            temporaryDirectory,
            "ifc-evidence",
            "converter-v1",
            scope,
            new BimLwRestrictedWorkerIdentity(
                "registry.invalid/worker@sha256:" + "c".repeat(64),
                "sha256:" + "c".repeat(64),
                "git-" + "d".repeat(40)
            )
        );
    }

    private static BimLwV2IfcWorkerRuntimePort.ModelIdentity source() {
        return new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
            503L,
            601L,
            18_497L,
            "asset-opaque-001",
            701L,
            801L,
            901L,
            "e".repeat(64),
            13L,
            "model/ifc"
        );
    }
}
