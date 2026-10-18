package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntimeException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PortableDockerBimWorkerPublicationFragmentsProbeFactoryTest {

    private static final String IMAGE_DIGEST = "c".repeat(64);
    private static final String IMAGE =
        "registry.example/zhuoyu/fragments-probe@sha256:" + IMAGE_DIGEST;

    @TempDir
    Path temporaryDirectory;

    @Test
    void independentlyProbesOneExactAttemptWithAHardenedDockerCommand()
        throws Exception {
        byte[] fragments = "exact-fragments-payload".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(fragments);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "a".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), fragments);
        Path snapshot = Files.write(
            temporaryDirectory.resolve("bim-lw-fragments-snapshot.frag"),
            fragments
        );
        Path docker = executable(temporaryDirectory.resolve("docker"));
        AtomicReference<PortableDockerFragmentsProbeCommand> launched =
            new AtomicReference<>();
        AtomicReference<Number> outputOwner = new AtomicReference<>();
        AtomicInteger ownershipChecks = new AtomicInteger();
        PortableDockerFragmentsProbeCommandExecutor executor = command -> {
            launched.set(command);
            outputOwner.set((Number) Files.getAttribute(
                command.outputRoot(),
                "unix:uid"
            ));
            assertThat(command.resultPath().getParent()).isDirectory();
            assertThat(Files.getPosixFilePermissions(
                command.resultPath().getParent()
            )).containsExactlyInAnyOrderElementsOf(
                PosixFilePermissions.fromString("rwx------")
            );
            Files.writeString(
                command.resultPath(),
                resultJson(checksum, fragments.length),
                StandardCharsets.UTF_8
            );
        };
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                executor
            );

        BimArtifactSemanticValidator.FragmentsProbeResult result = factory
            .create(
                packageRoot,
                PublicationTestFixtures.authorizedAttempt(7L),
                ownershipChecks::incrementAndGet
            )
            .inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
                snapshot,
                checksum,
                fragments.length
            ));

        assertThat(result.readChecksum()).isEqualTo(checksum);
        assertThat(result.readSizeBytes()).isEqualTo(fragments.length);
        assertThat(result.components()).hasSize(1);
        assertThat(ownershipChecks.get()).isGreaterThanOrEqualTo(6);
        PortableDockerFragmentsProbeCommand command = launched.get();
        assertThat(command.arguments()).contains(
            docker.toRealPath().toString(),
            "run",
            "--rm",
            "--pull=never",
            "--network=none",
            "--read-only",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--pids-limit=256",
            "--cpus=4",
            "--memory=8192m",
            "--memory-swap=8192m",
            IMAGE,
            "/app/dist/src/fragments-probe-cli.js",
            "--input",
            "/input/model.frag",
            "--output",
            "/output/probe-result/result.json"
        );
        assertThat(outputOwner.get().longValue()).isPositive();
        assertThat(command.arguments()).contains(
            "--user=" + outputOwner.get().longValue() + ":"
                + outputOwner.get().longValue()
        );
        assertThat(command.arguments()).noneMatch(argument ->
            argument.equals("sh")
                || argument.equals("bash")
                || argument.equals("-c")
        );
        assertThat(command.arguments()).anyMatch(argument ->
            argument.startsWith("--mount=type=bind,src=")
                && argument.contains("dst=/input/model.frag")
                && argument.endsWith(",readonly")
        );
        assertThat(command.arguments()).anyMatch(argument ->
            argument.startsWith("--mount=type=bind,src=")
                && argument.contains("dst=/output")
                && !argument.endsWith(",rw")
        );
        assertThat(command.arguments()).noneMatch(argument ->
            argument.startsWith("--mount=") && argument.endsWith(",rw")
        );
        assertThat(command.arguments()).contains(
            "--label=com.zhuoyu.bim.attempt-digest="
                + command.attemptIdentityDigest()
        );
        assertThat(command.outputRoot()).doesNotExist();
    }

    @Test
    void rejectsAContainerThatMakesThePrivateOutputDirectoryPublic()
        throws Exception {
        byte[] fragments = "exact-fragments-payload".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(fragments);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-permission-drift")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "b".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), fragments);
        Path snapshot = Files.write(
            temporaryDirectory.resolve("permission-drift-snapshot.frag"),
            fragments
        );
        Path docker = executable(
            temporaryDirectory.resolve("docker-permission-drift")
        );
        AtomicReference<Path> outputRoot = new AtomicReference<>();
        PortableDockerFragmentsProbeCommandExecutor executor = command -> {
            outputRoot.set(command.outputRoot());
            Files.setPosixFilePermissions(
                command.outputRoot(),
                PosixFilePermissions.fromString("rwxrwxrwx")
            );
            Files.createDirectories(command.resultPath().getParent());
            Files.writeString(
                command.resultPath(),
                resultJson(checksum, fragments.length),
                StandardCharsets.UTF_8
            );
        };
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                executor
            );

        assertThatThrownBy(() -> factory.create(
            packageRoot,
            PublicationTestFixtures.authorizedAttempt(7L),
            () -> { }
        ).inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
            snapshot,
            checksum,
            fragments.length
        )))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        assertThat(outputRoot.get()).doesNotExist();
    }

    @Test
    void rejectsSnapshotBytesThatDoNotMatchTheClaimedPackageChecksum()
        throws Exception {
        byte[] packageBytes = "package-fragments-A".getBytes(
            StandardCharsets.UTF_8
        );
        byte[] driftedSnapshotBytes = "package-fragments-B".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(packageBytes);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-sha-drift")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "d".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), packageBytes);
        Path snapshot = Files.write(
            temporaryDirectory.resolve("sha-drift-snapshot.frag"),
            driftedSnapshotBytes
        );
        Path docker = executable(temporaryDirectory.resolve("docker-sha-drift"));
        AtomicInteger launches = new AtomicInteger();
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                command -> launches.incrementAndGet()
            );

        assertThatThrownBy(() -> factory.create(
            packageRoot,
            PublicationTestFixtures.authorizedAttempt(7L),
            () -> { }
        ).inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
            snapshot,
            checksum,
            packageBytes.length
        )))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH");
        assertThat(launches).hasValue(0);
    }

    @Test
    void rejectsASymbolicLinkSnapshotWithoutLaunchingDocker() throws Exception {
        byte[] fragments = "symbolic-fragments-payload".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(fragments);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-symbolic-snapshot")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "e".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), fragments);
        Path snapshotTarget = Files.write(
            temporaryDirectory.resolve("snapshot-target.frag"),
            fragments
        );
        Path snapshotLink = Files.createSymbolicLink(
            temporaryDirectory.resolve("snapshot-link.frag"),
            snapshotTarget
        );
        Path docker = executable(
            temporaryDirectory.resolve("docker-symbolic-snapshot")
        );
        AtomicInteger launches = new AtomicInteger();
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                command -> launches.incrementAndGet()
            );

        assertThatThrownBy(() -> factory.create(
            packageRoot,
            PublicationTestFixtures.authorizedAttempt(7L),
            () -> { }
        ).inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
            snapshotLink,
            checksum,
            fragments.length
        )))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_PATH_INVALID");
        assertThat(launches).hasValue(0);
    }

    @Test
    void rejectsUnsafeOrIncompleteDockerConfiguration() throws Exception {
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-invalid-config")
        );
        Path docker = executable(
            temporaryDirectory.resolve("docker-invalid-config")
        );

        assertConfigurationRejected(
            publicationRoot,
            docker,
            "registry.example/zhuoyu/fragments-probe:latest",
            Duration.ofSeconds(5)
        );
        assertConfigurationRejected(
            publicationRoot,
            temporaryDirectory.resolve("missing-docker"),
            IMAGE,
            Duration.ofSeconds(5)
        );
        assertConfigurationRejected(
            publicationRoot,
            docker,
            IMAGE,
            Duration.ofMinutes(16)
        );
    }

    @Test
    void rechecksOwnershipAfterDockerAndRemovesItsPrivateOutput()
        throws Exception {
        byte[] fragments = "ownership-bound-fragments".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(fragments);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-ownership-loss")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "f".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), fragments);
        Path snapshot = Files.write(
            temporaryDirectory.resolve("ownership-loss-snapshot.frag"),
            fragments
        );
        Path docker = executable(
            temporaryDirectory.resolve("docker-ownership-loss")
        );
        AtomicBoolean owned = new AtomicBoolean(true);
        AtomicReference<Path> outputRoot = new AtomicReference<>();
        PortableDockerFragmentsProbeCommandExecutor executor = command -> {
            outputRoot.set(command.outputRoot());
            Files.createDirectories(command.resultPath().getParent());
            Files.writeString(
                command.resultPath(),
                resultJson(checksum, fragments.length),
                StandardCharsets.UTF_8
            );
            owned.set(false);
        };
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                executor
            );

        assertThatThrownBy(() -> factory.create(
            packageRoot,
            PublicationTestFixtures.authorizedAttempt(7L),
            () -> {
                if (!owned.get()) throw new IllegalStateException("not owned");
            }
        ).inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
            snapshot,
            checksum,
            fragments.length
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("not owned");
        assertThat(outputRoot.get()).doesNotExist();
    }

    @Test
    void removesItsPrivateOutputWhenDockerExecutionFails() throws Exception {
        byte[] fragments = "failed-docker-fragments".getBytes(
            StandardCharsets.UTF_8
        );
        String checksum = sha256(fragments);
        Path publicationRoot = privateDirectory(
            temporaryDirectory.resolve("publication-docker-failure")
        );
        Path packageRoot = privateDirectory(
            publicationRoot.resolve("bim-worker-candidate-" + "1".repeat(64))
        );
        Files.write(packageRoot.resolve("model.frag"), fragments);
        Path snapshot = Files.write(
            temporaryDirectory.resolve("docker-failure-snapshot.frag"),
            fragments
        );
        Path docker = executable(
            temporaryDirectory.resolve("docker-execution-failure")
        );
        AtomicReference<Path> outputRoot = new AtomicReference<>();
        PortableDockerFragmentsProbeCommandExecutor executor = command -> {
            outputRoot.set(command.outputRoot());
            Files.writeString(
                command.outputRoot().resolve("partial.tmp"),
                "partial",
                StandardCharsets.UTF_8
            );
            throw new BimFragmentsProbeRuntimeException(
                "BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED"
            );
        };
        var factory =
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                IMAGE,
                Duration.ofSeconds(5),
                executor
            );

        assertThatThrownBy(() -> factory.create(
            packageRoot,
            PublicationTestFixtures.authorizedAttempt(7L),
            () -> { }
        ).inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
            snapshot,
            checksum,
            fragments.length
        )))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
        assertThat(outputRoot.get()).doesNotExist();
    }

    private static void assertConfigurationRejected(
        Path publicationRoot,
        Path docker,
        String image,
        Duration timeout
    ) {
        assertThatThrownBy(() ->
            new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
                publicationRoot,
                docker,
                image,
                timeout,
                command -> { }
            )
        )
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_CONFIGURATION_INVALID");
    }

    private static Path executable(Path path) throws Exception {
        Files.writeString(path, "docker", StandardCharsets.UTF_8);
        assertThat(path.toFile().setExecutable(true, true)).isTrue();
        return path;
    }

    private static Path privateDirectory(Path path) throws Exception {
        return Files.createDirectory(
            path,
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content)
        );
    }

    private static String resultJson(String sha256, long sizeBytes) {
        return """
            {
              "schemaVersion":"bim-lw-fragments-probe/1",
              "workerBuildId":"sha256:%s",
              "input":{"sha256":"%s","sizeBytes":%d},
              "safeMetadataEvidence":{
                "schemaVersion":"bim-lw-safe-metadata-evidence/1",
                "scanned":true,
                "violations":0
              },
              "components":[{
                "localId":1,
                "sourceStableId":"ifc-guid-1",
                "ifcClass":"IfcWall"
              }],
              "triangleCount":12,
              "bounds":{"minimum":[0,0,0],"maximum":[1,1,1]}
            }
            """.formatted(IMAGE_DIGEST, sha256, sizeBytes);
    }
}
