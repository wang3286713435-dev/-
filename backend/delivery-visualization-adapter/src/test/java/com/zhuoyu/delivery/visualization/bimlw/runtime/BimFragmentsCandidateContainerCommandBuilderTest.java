package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsCandidateContainerCommandBuilderTest {

    private static final String IMAGE =
        "registry.example/zhuoyu/fragments-worker@sha256:" + "c".repeat(64);
    private static final String WORKER_BUILD = "sha256:" + "c".repeat(64);
    private static final String IFC_IMAGE_DIGEST =
        "sha256:" + "d".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void exposesTheFixedFragmentsIdentityUsedByTheDesiredTarget() throws Exception {
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThat(builder.converterVersion()).isEqualTo("3.4.7");
        assertThat(builder.workerBuildId()).isEqualTo(WORKER_BUILD);
    }

    @Test
    void rejectsABuildIdentityThatIsNotTheExactOciImageDigest() {
        assertThatThrownBy(() ->
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                "sha256:" + "d".repeat(64),
                runtimeIdentity()
            )
        ).isInstanceOf(BimLwRestrictedContainerRuntimeException.class);
    }

    @Test
    void freezesOneOfflineDigestPinnedFragmentsCandidateStage() throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeHostRuntimeIdentity identity = runtimeIdentity();
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                identity
            );

        BimFragmentsCandidateInvocation invocation =
            new BimFragmentsCandidateInvocation(
                fixture.attemptRoot(),
                fixture.source(),
                fixture.evidenceDirectory(),
                fixture.outputRoot(),
                fixture.candidateDirectory(),
                "model-opaque-001",
                IFC_IMAGE_DIGEST,
                executionScope()
            );
        BimLwRestrictedContainerCommand command = builder.build(invocation);
        BimLwRestrictedContainerCommand repeated = builder.build(invocation);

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
            "--env=NODE_OPTIONS=--max-old-space-size=6144",
            "--mount=type=bind,src=" + fixture.source().toRealPath()
                + ",dst=/input/source.ifc,ro=true",
            "--mount=type=bind,src=" + fixture.evidenceDirectory().toRealPath()
                + ",dst=/evidence,ro=true",
            "--mount=type=bind,src=" + fixture.outputRoot().toRealPath()
                + ",dst=/output",
            IMAGE,
            "/app/dist/src/candidate-bootstrap.js",
            "--input",
            "/input/source.ifc",
            "--evidence",
            "/evidence",
            "--output",
            "/output/candidate-package",
            "--worker-build-id",
            WORKER_BUILD,
            "--ifc-image-digest",
            IFC_IMAGE_DIGEST,
            "--model-id",
            "model-opaque-001"
        );
        assertThat(command.arguments()).noneMatch(
            argument -> argument.contains("rw=true")
        );
        assertThat(command.arguments()).doesNotContain("sh", "bash", "-c");
        assertThat(command.arguments()).contains("--rm");
        assertThat(command.containerName())
            .matches("bim-lw-fragments-candidate-[a-f0-9]{64}");
        assertThat(repeated.containerName()).isEqualTo(command.containerName());
        assertThat(repeated.cidFile()).isEqualTo(command.cidFile());
        assertThat(command.arguments().stream()
            .filter(argument ->
                argument.startsWith("--name=")
                    || argument.startsWith("--cidfile=")
                    || argument.startsWith("--label=")
            )
            .toList())
            .noneMatch(argument -> argument.contains("e1test01"));
        assertThat(command.cidFile()).isEqualTo(
            fixture.attemptRoot().toRealPath().resolve(
                "." + command.containerName() + ".cid"
            )
        );
        assertThat(command.arguments()).contains(
            "--cidfile=" + command.cidFile(),
            "--label="
                + BimLwRestrictedContainerLifecycle.EXECUTION_HASH_LABEL
                + "=" + executionScope().executionHash(),
            "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL
                + "=fragments-candidate",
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
                + "=" + WORKER_BUILD
        );
        Path candidate = fixture.outputRoot().toRealPath().resolve(
            "candidate-package"
        );
        assertThat(command.outputDirectory()).isEqualTo(candidate);
        assertThat(command.manifestPath()).isEqualTo(
            candidate.resolve("manifest.json")
        );
        assertThat(command.workerIdentity()).isEqualTo(
            new BimLwRestrictedWorkerIdentity(
                IMAGE,
                "sha256:" + "c".repeat(64),
                WORKER_BUILD
            )
        );
    }

    @Test
    void usesFixedNonRootDockerDesktopCandidateWithoutPodmanOnlyFlags()
        throws Exception {
        Fixture fixture = fixture();
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/usr/local/bin/docker"),
                BimLwContainerRuntimeKind.DOCKER_DESKTOP_CANDIDATE,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity(),
                "Darwin"
            );

        BimLwRestrictedContainerCommand command = builder.build(
            new BimFragmentsCandidateInvocation(
                fixture.attemptRoot(),
                fixture.source(),
                fixture.evidenceDirectory(),
                fixture.outputRoot(),
                fixture.candidateDirectory(),
                "model-opaque-001",
                IFC_IMAGE_DIGEST,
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
    void rejectsOneOversizedEvidenceJsonBeforeContainerLaunch()
        throws Exception {
        Fixture fixture = fixture();
        Path oversized = fixture.evidenceDirectory().resolve(
            "component-index.json"
        );
        Files.setPosixFilePermissions(oversized, permissions("rw-------"));
        try (var channel = Files.newByteChannel(
            oversized,
            Set.of(StandardOpenOption.WRITE)
        )) {
            channel.position(
                BimLwRestrictedContainerPaths.MAX_EVIDENCE_FILE_BYTES
            );
            channel.write(java.nio.ByteBuffer.wrap(new byte[] { 1 }));
        }
        Files.setPosixFilePermissions(oversized, permissions("r--------"));
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThatThrownBy(() -> builder.build(
            new BimFragmentsCandidateInvocation(
                fixture.attemptRoot(),
                fixture.source(),
                fixture.evidenceDirectory(),
                fixture.outputRoot(),
                fixture.candidateDirectory(),
                "model-opaque-001",
                IFC_IMAGE_DIGEST,
                executionScope()
            )
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_RUNTIME_INVALID"
            );
    }

    @Test
    void rejectsTraversalLikeModelIdentityBeforeLaunching() throws Exception {
        Fixture fixture = fixture();
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThatThrownBy(() -> builder.build(
            new BimFragmentsCandidateInvocation(
                fixture.attemptRoot(),
                fixture.source(),
                fixture.evidenceDirectory(),
                fixture.outputRoot(),
                fixture.candidateDirectory(),
                "../other-model",
                IFC_IMAGE_DIGEST,
                executionScope()
            )
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_RUNTIME_INVALID"
            );
    }

    @Test
    void rejectsEvidenceWithoutItsManifestBeforeLaunching() throws Exception {
        Fixture fixture = fixture();
        Files.delete(fixture.evidenceDirectory().resolve("manifest.json"));
        BimFragmentsCandidateContainerCommandBuilder builder =
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/opt/homebrew/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IMAGE,
                WORKER_BUILD,
                runtimeIdentity()
            );

        assertThatThrownBy(() -> builder.build(
            new BimFragmentsCandidateInvocation(
                fixture.attemptRoot(),
                fixture.source(),
                fixture.evidenceDirectory(),
                fixture.outputRoot(),
                fixture.candidateDirectory(),
                "model-opaque-001",
                IFC_IMAGE_DIGEST,
                executionScope()
            )
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_RUNTIME_INVALID"
            );
    }

    private Fixture fixture() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwx------"));
        Path marker = attemptRoot.resolve(".bim-lw-cleanup");
        Files.writeString(marker, "f".repeat(64));
        Files.setPosixFilePermissions(marker, permissions("r--------"));
        Path input = Files.createDirectory(attemptRoot.resolve("input"));
        Files.setPosixFilePermissions(input, permissions("rwx------"));
        Path source = input.resolve("source.ifc");
        Files.writeString(source, "ISO-10303-21;");
        Files.setPosixFilePermissions(source, permissions("r--------"));
        Path evidence = Files.createDirectory(attemptRoot.resolve("evidence"));
        Files.setPosixFilePermissions(evidence, permissions("rwx------"));
        Files.writeString(evidence.resolve("manifest.json"), "{}");
        Files.writeString(evidence.resolve("model-metadata.json"), "{}");
        Files.writeString(evidence.resolve("component-index.json"), "{}");
        Files.writeString(evidence.resolve("quality-report.json"), "{}");
        for (String name : new String[] {
            "manifest.json",
            "model-metadata.json",
            "component-index.json",
            "quality-report.json"
        }) {
            Files.setPosixFilePermissions(
                evidence.resolve(name),
                permissions("r--------")
            );
        }
        Path outputRoot = Files.createDirectory(
            attemptRoot.resolve("fragments-output")
        );
        Files.setPosixFilePermissions(outputRoot, permissions("rwx------"));
        return new Fixture(
            attemptRoot,
            source,
            evidence,
            outputRoot,
            outputRoot.resolve("candidate-package")
        );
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

    private static BimLwV2ContainerExecutionScope executionScope() {
        return new BimLwV2ContainerExecutionScope(
            "e1test01",
            "sha256:" + "e".repeat(64)
        );
    }

    private static Set<PosixFilePermission> permissions(String value) {
        return java.nio.file.attribute.PosixFilePermissions.fromString(value);
    }

    private record Fixture(
        Path attemptRoot,
        Path source,
        Path evidenceDirectory,
        Path outputRoot,
        Path candidateDirectory
    ) {
    }
}
