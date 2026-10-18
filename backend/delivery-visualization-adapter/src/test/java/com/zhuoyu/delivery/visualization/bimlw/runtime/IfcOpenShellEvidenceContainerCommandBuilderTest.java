package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IfcOpenShellEvidenceContainerCommandBuilderTest {

    private static final String IMAGE =
        "registry.example/zhuoyu/ifc-worker@sha256:" + "a".repeat(64);
    private static final String WORKER_BUILD = "git-" + "b".repeat(40);

    @TempDir
    Path temporaryDirectory;

    @Test
    void exposesTheFixedAnalysisIdentityUsedByTheCandidateConfig() throws Exception {
        IfcOpenShellEvidenceContainerCommandBuilder builder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThat(builder.converterVersion()).isEqualTo("0.8.5");
        assertThat(builder.workerBuildId()).isEqualTo(WORKER_BUILD);
    }

    @Test
    void freezesOneOfflineDigestPinnedIfcEvidenceStage() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwx------"));
        createCleanupMarker(attemptRoot);
        Path inputRoot = Files.createDirectory(attemptRoot.resolve("input"));
        Files.setPosixFilePermissions(inputRoot, permissions("rwx------"));
        Path source = inputRoot.resolve("source.ifc");
        Files.writeString(source, "ISO-10303-21;");
        Files.setPosixFilePermissions(source, permissions("r--------"));
        Path outputRoot = Files.createDirectory(
            attemptRoot.resolve("ifc-evidence-output")
        );
        Files.setPosixFilePermissions(outputRoot, permissions("rwx------"));
        Path evidence = outputRoot.resolve("evidence");
        BimFragmentsProbeHostRuntimeIdentity identity = runtimeIdentity();
        IfcOpenShellEvidenceContainerCommandBuilder builder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                identity
            );

        IfcOpenShellEvidenceInvocation invocation =
            new IfcOpenShellEvidenceInvocation(
                attemptRoot,
                source,
                outputRoot,
                evidence,
                executionScope()
            );
        BimLwRestrictedContainerCommand command = builder.build(invocation);
        BimLwRestrictedContainerCommand repeated = builder.build(invocation);
        BimLwRestrictedContainerCommand anotherExecution = builder.build(
            new IfcOpenShellEvidenceInvocation(
                attemptRoot,
                source,
                outputRoot,
                evidence,
                new BimLwV2ContainerExecutionScope(
                    "e1test02",
                    executionScope().sourceBindingDigest()
                )
            )
        );

        assertThat(command.arguments()).containsSubsequence(
            "/opt/homebrew/bin/podman",
            "run",
            "--pull=never",
            "--network=none",
            "--http-proxy=false",
            "--read-only",
            "--ipc=none",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--userns=keep-id",
            "--user=" + identity.containerUser(),
            "--pids-limit=256",
            "--cpus=4",
            "--memory=8192m",
            "--memory-swap=8192m"
        );
        assertThat(command.arguments()).contains(
            "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
            "--ulimit=nofile=4096:4096",
            "--ulimit=fsize=4294967296:4294967296",
            "--env=HOME=/tmp",
            "--env=TMPDIR=/tmp",
            "--env=PYTHONDONTWRITEBYTECODE=1",
            "--env=PYTHONUNBUFFERED=1",
            "--entrypoint=zhuoyu-ifc-evidence",
            IMAGE,
            "--attempt-root",
            "/attempt",
            "--source",
            "input/source.ifc",
            "--output",
            "output/evidence",
            "--worker-build-id",
            WORKER_BUILD
        );
        assertThat(command.arguments()).doesNotContain(
            "--preset",
            "balanced",
            "--threads"
        );
        assertThat(command.expectedOutputFiles()).containsExactlyInAnyOrder(
            "manifest.json",
            "model-metadata.json",
            "component-index.json",
            "quality-report.json"
        );
        assertThat(command.maxOutputBytes()).isEqualTo(
            BimLwRestrictedContainerPaths.MAX_EVIDENCE_TOTAL_BYTES
        );
        assertThat(command.arguments()).noneMatch(
            argument -> argument.contains("rw=true")
        );
        assertThat(command.arguments()).contains(
            "--mount=type=bind,src=" + source.toRealPath()
                + ",dst=/attempt/input/source.ifc,ro=true",
            "--mount=type=bind,src=" + outputRoot.toRealPath()
                + ",dst=/attempt/output"
        );
        assertThat(command.arguments()).doesNotContain("sh", "bash", "-c");
        assertThat(command.arguments()).contains("--rm");
        assertThat(command.containerName())
            .matches("bim-lw-ifc-evidence-[a-f0-9]{64}");
        assertThat(repeated.containerName()).isEqualTo(command.containerName());
        assertThat(repeated.cidFile()).isEqualTo(command.cidFile());
        assertThat(anotherExecution.containerName())
            .isNotEqualTo(command.containerName());
        assertThat(command.arguments().stream()
            .filter(argument ->
                argument.startsWith("--name=")
                    || argument.startsWith("--cidfile=")
                    || argument.startsWith("--label=")
            )
            .toList())
            .noneMatch(argument -> argument.contains("e1test01"));
        assertThat(command.cidFile()).isEqualTo(
            attemptRoot.toRealPath().resolve(
                "." + command.containerName() + ".cid"
            )
        );
        assertThat(command.arguments()).contains(
            "--cidfile=" + command.cidFile(),
            "--label="
                + BimLwRestrictedContainerLifecycle.EXECUTION_HASH_LABEL
                + "=" + executionScope().executionHash(),
            "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL
                + "=ifc-evidence",
            "--label=" + BimLwRestrictedContainerLifecycle.PURPOSE_LABEL
                + "=conversion",
            "--label="
                + BimLwRestrictedContainerLifecycle.SOURCE_BINDING_LABEL
                + "=" + executionScope().sourceBindingDigest(),
            "--label="
                + BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL
                + "=" + command.lifecycle().cleanupMarkerHash(),
            "--label="
                + BimLwRestrictedContainerLifecycle.EXPECTED_IMAGE_LABEL
                + "=sha256:" + "a".repeat(64)
        );
        Path canonicalEvidence = outputRoot.toRealPath().resolve("evidence");
        assertThat(command.outputDirectory()).isEqualTo(canonicalEvidence);
        assertThat(command.manifestPath()).isEqualTo(
            canonicalEvidence.resolve("manifest.json")
        );
        assertThat(command.workerIdentity()).isEqualTo(
            new BimLwRestrictedWorkerIdentity(
                IMAGE,
                "sha256:" + "a".repeat(64),
                WORKER_BUILD
            )
        );
    }

    @Test
    void rejectsAGroupWritableAttemptRootBeforeLaunching() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("unsafe-attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwxrwx---"));
        Path inputRoot = Files.createDirectory(attemptRoot.resolve("input"));
        Path source = inputRoot.resolve("source.ifc");
        Files.writeString(source, "ISO-10303-21;");
        Path outputRoot = Files.createDirectory(attemptRoot.resolve("output"));
        IfcOpenShellEvidenceContainerCommandBuilder builder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThatThrownBy(() -> builder.build(
            new IfcOpenShellEvidenceInvocation(
                attemptRoot,
                source,
                outputRoot,
                outputRoot.resolve("evidence"),
                executionScope()
            )
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_RUNTIME_INVALID");
    }

    @Test
    void usesFixedNonRootDockerDesktopCandidateWithoutPodmanOnlyFlags()
        throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("docker-attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwx------"));
        createCleanupMarker(attemptRoot);
        Path inputRoot = Files.createDirectory(attemptRoot.resolve("input"));
        Files.setPosixFilePermissions(inputRoot, permissions("rwx------"));
        Path source = inputRoot.resolve("source.ifc");
        Files.writeString(source, "ISO-10303-21;");
        Files.setPosixFilePermissions(source, permissions("r--------"));
        Path outputRoot = Files.createDirectory(attemptRoot.resolve("output"));
        Files.setPosixFilePermissions(outputRoot, permissions("rwx------"));
        IfcOpenShellEvidenceContainerCommandBuilder builder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/usr/local/bin/docker"),
                BimLwContainerRuntimeKind.DOCKER_DESKTOP_CANDIDATE,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity(),
                "Darwin"
            );

        BimLwRestrictedContainerCommand command = builder.build(
            new IfcOpenShellEvidenceInvocation(
                attemptRoot,
                source,
                outputRoot,
                outputRoot.resolve("evidence"),
                executionScope()
            )
        );

        assertThat(command.arguments()).contains("--user=65532:65532");
        assertThat(command.arguments()).doesNotContain(
            "--userns=keep-id",
            "--http-proxy=false"
        );
        assertThat(command.lifecycle().runtimeExecutable()).isEqualTo(
            Path.of("/usr/local/bin/docker")
        );
    }

    @Test
    void rejectsDockerCandidateRuntimeOutsideDarwin() throws Exception {
        assertThatThrownBy(() ->
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/usr/bin/docker"),
                BimLwContainerRuntimeKind.DOCKER_DESKTOP_CANDIDATE,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity(),
                "Linux"
            )
        ).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_RUNTIME_INVALID");
    }

    @Test
    void rejectsASymlinkedIfcSnapshotBeforeLaunching() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("symlink-attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwx------"));
        Path inputRoot = Files.createDirectory(attemptRoot.resolve("input"));
        Files.setPosixFilePermissions(inputRoot, permissions("rwx------"));
        Path actual = attemptRoot.resolve("actual.ifc");
        Files.writeString(actual, "ISO-10303-21;");
        Path source = inputRoot.resolve("source.ifc");
        Files.createSymbolicLink(source, actual);
        Path outputRoot = Files.createDirectory(attemptRoot.resolve("output"));
        Files.setPosixFilePermissions(outputRoot, permissions("rwx------"));
        IfcOpenShellEvidenceContainerCommandBuilder builder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThatThrownBy(() -> builder.build(
            new IfcOpenShellEvidenceInvocation(
                attemptRoot,
                source,
                outputRoot,
                outputRoot.resolve("evidence"),
                executionScope()
            )
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_RUNTIME_INVALID");
    }

    private BimFragmentsProbeHostRuntimeIdentity runtimeIdentity()
        throws Exception {
        Path home = Files.createDirectory(
            temporaryDirectory.resolve("host-home")
        );
        Path runtime = Files.createDirectory(
            temporaryDirectory.resolve("host-runtime")
        );
        return new BimFragmentsProbeHostRuntimeIdentity(
            ((Number) Files.getAttribute(
                temporaryDirectory,
                "unix:uid"
            )).longValue(),
            ((Number) Files.getAttribute(
                temporaryDirectory,
                "unix:gid"
            )).longValue(),
            home,
            runtime
        );
    }

    private static void createCleanupMarker(Path attemptRoot)
        throws Exception {
        Path marker = attemptRoot.resolve(".bim-lw-cleanup");
        Files.writeString(marker, "f".repeat(64));
        Files.setPosixFilePermissions(marker, permissions("r--------"));
    }

    private static BimLwV2ContainerExecutionScope executionScope() {
        return new BimLwV2ContainerExecutionScope(
            "e1test01",
            "sha256:" + "e".repeat(64)
        );
    }

    private static Set<PosixFilePermission> permissions(String value) {
        return java.nio.file.attribute.PosixFilePermissions.fromString(value);
    }
}
