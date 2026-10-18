package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RestrictedBimLwV2IfcWorkerRuntimeAdapterTest {

    private static final String IFC_IMAGE_DIGEST =
        "sha256:" + "a".repeat(64);
    private static final String IFC_IMAGE =
        "registry.example/ifc@" + IFC_IMAGE_DIGEST;
    private static final String IFC_BUILD = "git-" + "b".repeat(40);
    private static final String FRAGMENTS_IMAGE =
        "registry.example/fragments@sha256:" + "c".repeat(64);
    private static final String FRAGMENTS_BUILD =
        "sha256:" + "c".repeat(64);
    private static final String CONFIG_HASH =
        BimLwV2OpenIfcConfigIdentity.configHash(
            "0.8.5",
            IFC_BUILD,
            IFC_IMAGE_DIGEST
        );

    @TempDir
    Path temporaryDirectory;

    @Test
    void executesBothFixedStagesAndReturnsTheExactCandidateAndProbe()
        throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AdapterLifecycleDaemon daemon = new AdapterLifecycleDaemon(
            arguments -> {
                if (arguments.contains("--entrypoint=zhuoyu-ifc-evidence")) {
                    return ifcProcess(fixture.outputRoot());
                }
                if (arguments.contains("/app/dist/src/candidate-bootstrap.js")) {
                    return fragmentsProcess(fixture.outputRoot());
                }
                throw new AssertionError("unexpected conversion launch");
            }
        );
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                hostIdentity,
                Duration.ofSeconds(2)
            );
        BimArtifactSemanticValidator.FragmentsProbe probe = snapshot -> {
            throw new AssertionError("publication owns probe execution");
        };
        RestrictedBimLwV2IfcWorkerRuntimeAdapter adapter =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                new IfcOpenShellEvidenceContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    IFC_IMAGE,
                    IFC_BUILD,
                    hostIdentity
                ),
                new BimFragmentsCandidateContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    FRAGMENTS_IMAGE,
                    FRAGMENTS_BUILD,
                    hostIdentity
                ),
                runner,
                probe
            );

        BimLwV2IfcWorkerRuntimePort.CandidateResult result = adapter.execute(
            command(fixture)
        );

        assertThat(daemon.runLaunches).hasSize(2);
        assertThat(daemon.runLaunches.get(0)).contains(
            "--entrypoint=zhuoyu-ifc-evidence",
            IFC_IMAGE
        );
        assertThat(daemon.runLaunches.get(1)).contains(
            FRAGMENTS_IMAGE,
            "/app/dist/src/candidate-bootstrap.js",
            "--ifc-image-digest",
            IFC_IMAGE_DIGEST,
            "--model-id",
            "model-601-revision-701"
        );
        assertThat(result.packageRoot()).isEqualTo(
            fixture.outputRoot()
                .resolve("fragments-candidate-stage")
                .resolve("candidate-package")
                .toRealPath()
        );
        assertThat(result.fragmentsProbe()).isSameAs(probe);
        assertThat(
            fixture.outputRoot()
                .resolve("ifc-evidence-stage/evidence/manifest.json")
        ).isRegularFile();
    }

    @ParameterizedTest
    @MethodSource("mismatchedDesiredTargets")
    void rejectsAnyMismatchedTargetBeforeCreatingStagesOrLaunchingWorkers(
        BimLwV2DesiredTarget mismatchedTarget
    )
        throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AtomicInteger launches = new AtomicInteger();
        RestrictedBimLwV2IfcWorkerRuntimeAdapter adapter =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                new IfcOpenShellEvidenceContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    IFC_IMAGE,
                    IFC_BUILD,
                    hostIdentity
                ),
                new BimFragmentsCandidateContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    FRAGMENTS_IMAGE,
                    FRAGMENTS_BUILD,
                    hostIdentity
                ),
                new BimLwRestrictedContainerProcessRunner(
                    request -> {
                        launches.incrementAndGet();
                        return FakeProcess.exited(0, new byte[0]);
                    },
                    hostIdentity,
                    Duration.ofSeconds(2)
                ),
                snapshot -> {
                    throw new AssertionError("publication owns probe execution");
                }
            );

        assertThatThrownBy(() -> adapter.execute(command(
            fixture,
            mismatchedTarget
        )))
            .isInstanceOf(BimLwV2IfcWorkerRuntimeException.class)
            .satisfies(failure -> assertThat(
                ((BimLwV2IfcWorkerRuntimeException) failure).code()
            ).isEqualTo("BIM_LW_RUNTIME_TARGET_MISMATCH"));
        assertThat(launches).hasValue(0);
        assertThat(fixture.outputRoot()).doesNotExist();
    }

    private static Stream<BimLwV2DesiredTarget> mismatchedDesiredTargets() {
        return Stream.of(
            new BimLwV2DesiredTarget(
                "sha256:" + "e".repeat(64),
                "3.4.7",
                CONFIG_HASH,
                IFC_IMAGE_DIGEST
            ),
            new BimLwV2DesiredTarget(
                FRAGMENTS_BUILD,
                "3.4.8",
                CONFIG_HASH,
                IFC_IMAGE_DIGEST
            ),
            new BimLwV2DesiredTarget(
                FRAGMENTS_BUILD,
                "3.4.7",
                "f".repeat(64),
                IFC_IMAGE_DIGEST
            ),
            new BimLwV2DesiredTarget(
                FRAGMENTS_BUILD,
                "3.4.7",
                CONFIG_HASH,
                "sha256:" + "f".repeat(64)
            )
        );
    }

    @Test
    void rejectsAnExecutionScopeReboundToAnotherSourceBeforeLaunching()
        throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AtomicInteger launches = new AtomicInteger();
        RestrictedBimLwV2IfcWorkerRuntimeAdapter adapter =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                new IfcOpenShellEvidenceContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    IFC_IMAGE,
                    IFC_BUILD,
                    hostIdentity
                ),
                new BimFragmentsCandidateContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    FRAGMENTS_IMAGE,
                    FRAGMENTS_BUILD,
                    hostIdentity
                ),
                new BimLwRestrictedContainerProcessRunner(
                    request -> {
                        launches.incrementAndGet();
                        return FakeProcess.exited(0, new byte[0]);
                    },
                    hostIdentity,
                    Duration.ofSeconds(2)
                ),
                snapshot -> {
                    throw new AssertionError("publication owns probe execution");
                }
            );
        BimLwV2IfcWorkerRuntimePort.Command valid = command(fixture);
        BimLwV2IfcWorkerRuntimePort.Command rebound =
            new BimLwV2IfcWorkerRuntimePort.Command(
                valid.sourcePath(),
                valid.outputRoot(),
                valid.modelIdentity(),
                valid.desiredTarget(),
                valid.ownershipProbe(),
                valid.localSourceIdentity(),
                new BimLwV2ContainerExecutionScope(
                    valid.executionScope().executionId(),
                    "sha256:" + "9".repeat(64)
                )
            );

        assertThatThrownBy(() -> adapter.execute(rebound))
            .isInstanceOf(BimLwV2IfcWorkerRuntimeException.class)
            .satisfies(failure -> assertThat(
                ((BimLwV2IfcWorkerRuntimeException) failure).code()
            ).isEqualTo("BIM_LW_RUNTIME_SCOPE_INVALID"));
        assertThat(launches).hasValue(0);
        assertThat(fixture.outputRoot()).doesNotExist();
    }

    @Test
    void rejectsASameUidSourceReplacementBeforeTheIfcStage() throws Exception {
        Fixture fixture = fixture();
        BimLwV2IfcWorkerRuntimePort.Command command = command(fixture);
        Path replacement = fixture.source().resolveSibling("replacement.ifc");
        Files.writeString(replacement, "ISO-10303-21;");
        Files.setPosixFilePermissions(replacement, permissions("r--------"));
        Files.move(
            replacement,
            fixture.source(),
            StandardCopyOption.REPLACE_EXISTING
        );
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AdapterLifecycleDaemon daemon = new AdapterLifecycleDaemon(
            arguments -> {
                throw new AssertionError("replaced source reached a worker");
            }
        );

        assertThatThrownBy(() -> adapter(hostIdentity, daemon).execute(command))
            .isInstanceOf(BimLwV2IfcWorkerRuntimeException.class)
            .satisfies(failure -> assertThat(
                ((BimLwV2IfcWorkerRuntimeException) failure).code()
            ).isEqualTo("BIM_LW_RUNTIME_SOURCE_IDENTITY_CHANGED"));
        assertThat(daemon.runLaunches).isEmpty();
        assertThat(fixture.outputRoot()).doesNotExist();
    }

    @Test
    void rejectsSameInodeContentTamperingBeforeTheFragmentsStage()
        throws Exception {
        Fixture fixture = fixture();
        BimLwV2IfcWorkerRuntimePort.Command command = command(fixture);
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AdapterLifecycleDaemon daemon = new AdapterLifecycleDaemon(
            arguments -> {
                if (arguments.contains("--entrypoint=zhuoyu-ifc-evidence")) {
                    FakeProcess result = ifcProcess(fixture.outputRoot());
                    Files.setPosixFilePermissions(
                        fixture.source(),
                        permissions("rw-------")
                    );
                    Files.writeString(fixture.source(), "ISO-10303-22;");
                    Files.setPosixFilePermissions(
                        fixture.source(),
                        permissions("r--------")
                    );
                    return result;
                }
                throw new AssertionError("tampered source reached fragments");
            }
        );

        assertThatThrownBy(() -> adapter(hostIdentity, daemon).execute(command))
            .isInstanceOf(BimLwV2IfcWorkerRuntimeException.class)
            .satisfies(failure -> assertThat(
                ((BimLwV2IfcWorkerRuntimeException) failure).code()
            ).isEqualTo("BIM_LW_RUNTIME_SOURCE_IDENTITY_CHANGED"));
        assertThat(daemon.runLaunches).hasSize(1);
        assertThat(fixture.outputRoot()).doesNotExist();
    }

    @Test
    void mapsOneAllowlistedIfcRejectionToAFinalAttemptFailure()
        throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeHostRuntimeIdentity hostIdentity = runtimeIdentity();
        AdapterLifecycleDaemon daemon = new AdapterLifecycleDaemon(
            arguments -> FakeProcess.failed(
                2,
                (
                    "{\"errorCode\":\"IFC_HEADER_INVALID\"," +
                        "\"message\":\"sensitive physical path\"," +
                        "\"status\":\"FAILED\"}\n"
                ).getBytes(StandardCharsets.UTF_8)
            )
        );
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                hostIdentity,
                Duration.ofSeconds(2)
            );
        RestrictedBimLwV2IfcWorkerRuntimeAdapter adapter =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                new IfcOpenShellEvidenceContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    IFC_IMAGE,
                    IFC_BUILD,
                    hostIdentity
                ),
                new BimFragmentsCandidateContainerCommandBuilder(
                    Path.of("/usr/bin/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    FRAGMENTS_IMAGE,
                    FRAGMENTS_BUILD,
                    hostIdentity
                ),
                runner,
                snapshot -> {
                    throw new AssertionError("publication owns probe execution");
                }
            );

        assertThatThrownBy(() -> adapter.execute(command(fixture)))
            .isInstanceOf(BimLwV2IfcWorkerRuntimeException.class)
            .satisfies(failure -> {
                BimLwV2IfcWorkerRuntimeException typed =
                    (BimLwV2IfcWorkerRuntimeException) failure;
                assertThat(typed.code()).isEqualTo(
                    "BIM_LW_IFC_EVIDENCE_IFC_HEADER_INVALID"
                );
                assertThat(typed.disposition()).isEqualTo(
                    BimLwV2IfcWorkerRuntimeException.Disposition.FINAL
                );
                assertThat(typed.getMessage())
                    .doesNotContain("sensitive", "path");
            });
        assertThat(daemon.runLaunches).hasSize(1);
        assertThat(fixture.outputRoot()).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ARTIFACT_SET_EXISTS",
        "IFC_EXTERNAL_SCAN_FAILED",
        "IFC_SNAPSHOT_WRITE_FAILED"
    })
    void classifiesTransientTypedIfcFailuresAsRetryable(String suffix) {
        assertThat(
            RestrictedBimLwV2IfcWorkerRuntimeAdapter.disposition(
                "BIM_LW_IFC_EVIDENCE_" + suffix
            )
        ).isEqualTo(BimLwV2IfcWorkerRuntimeException.Disposition.RETRYABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
        "IFC_GEOMETRY_INVALID",
        "IFC_GEOMETRY_EMPTY",
        "IFC_GEOMETRY_LIMIT_EXCEEDED",
        "IFC_GLOBAL_ID_DUPLICATE",
        "IFC_GLOBAL_ID_INVALID",
        "IFC_HEADER_INVALID",
        "IFC_PARSE_FAILED",
        "IFC_PRODUCT_LIMIT_EXCEEDED",
        "IFC_PROJECT_INVALID",
        "IFC_SNAPSHOT_SOURCE_LIMIT",
        "IFC_SNAPSHOT_ANALYSIS_MISMATCH",
        "IFC_SNAPSHOT_CHANGED",
        "IFC_SNAPSHOT_DIRECTORY_INVALID",
        "IFC_SNAPSHOT_SOURCE_CHANGED",
        "IFC_SNAPSHOT_SOURCE_INVALID",
        "IFC_SOURCE_CHANGED",
        "IFC_SOURCE_TOO_LARGE",
        "IFC_SOURCE_UNSAFE",
        "IFC_UNITS_INVALID",
        "WORKER_BUILD_ID_MISMATCH",
        "WORKER_BUILD_NOT_IMMUTABLE",
        "WORKER_CREDENTIALS_FORBIDDEN",
        "WORKER_IMAGE_BUILD_ID_MISSING",
        "WORKER_INPUT_REJECTED"
    })
    void classifiesDeterministicTypedIfcFailuresAsFinal(String suffix) {
        assertThat(
            RestrictedBimLwV2IfcWorkerRuntimeAdapter.disposition(
                "BIM_LW_IFC_EVIDENCE_" + suffix
            )
        ).isEqualTo(BimLwV2IfcWorkerRuntimeException.Disposition.FINAL);
    }

    private FakeProcess ifcProcess(Path outputRoot) throws Exception {
        Path evidence = Files.createDirectory(
            outputRoot.resolve("ifc-evidence-stage/evidence")
        );
        for (String file : Set.of(
            "model-metadata.json",
            "component-index.json",
            "quality-report.json"
        )) {
            Files.writeString(evidence.resolve(file), "x");
        }
        Files.writeString(
            evidence.resolve("manifest.json"),
            """
            {
              "manifestSchemaVersion":"bim-lw-ifc-analysis/1",
              "profile":"IFC_OPEN_SHELL_ANALYSIS_V1",
              "stage":"IFC_ANALYSIS",
              "publicationState":"CANDIDATE_UNBOUND",
              "readyForBimView":false,
              "converter":{"workerBuildId":"%s"}
            }
            """.formatted(IFC_BUILD)
        );
        return FakeProcess.exited(
            0,
            (
                "{\"manifest\":\"output/evidence/manifest.json\"," +
                    "\"profile\":\"IFC_OPEN_SHELL_ANALYSIS_V1\"," +
                    "\"status\":\"SUCCEEDED\"}\n"
            ).getBytes(StandardCharsets.UTF_8)
        );
    }

    private RestrictedBimLwV2IfcWorkerRuntimeAdapter adapter(
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        BimLwRestrictedContainerProcessRunner.ProcessFactory processFactory
    ) {
        return new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
            new IfcOpenShellEvidenceContainerCommandBuilder(
                Path.of("/usr/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                IFC_IMAGE,
                IFC_BUILD,
                hostIdentity
            ),
            new BimFragmentsCandidateContainerCommandBuilder(
                Path.of("/usr/bin/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                FRAGMENTS_IMAGE,
                FRAGMENTS_BUILD,
                hostIdentity
            ),
            new BimLwRestrictedContainerProcessRunner(
                processFactory,
                hostIdentity,
                Duration.ofSeconds(2)
            ),
            snapshot -> {
                throw new AssertionError("publication owns probe execution");
            }
        );
    }

    private FakeProcess fragmentsProcess(Path outputRoot) throws Exception {
        Path candidate = Files.createDirectory(
            outputRoot.resolve(
                "fragments-candidate-stage/candidate-package"
            )
        );
        for (String file : Set.of(
            "model.frag",
            "properties.json",
            "relations.json",
            "component-index.json",
            "model-metadata.json",
            "quality-report.json",
            "thumbnail.png",
            "preview.png"
        )) {
            Files.writeString(candidate.resolve(file), "x");
        }
        Files.writeString(
            candidate.resolve("manifest.json"),
            """
            {
              "manifestSchemaVersion":"bim-lw-artifact-set/1",
              "profile":"BIM_VIEW",
              "publicationState":"CANDIDATE_UNBOUND",
              "readyForBimView":false,
              "converter":{"workerBuildId":"%s"}
            }
            """.formatted(FRAGMENTS_BUILD)
        );
        return FakeProcess.exited(
            0,
            (
                "{\"manifestPath\":" +
                    "\"/output/candidate-package/manifest.json\"," +
                    "\"publicationState\":\"CANDIDATE_UNBOUND\"," +
                    "\"readyForBimView\":false}\n"
            ).getBytes(StandardCharsets.UTF_8)
        );
    }

    private BimLwV2IfcWorkerRuntimePort.Command command(Fixture fixture) {
        return command(
            fixture,
            new BimLwV2DesiredTarget(
                FRAGMENTS_BUILD,
                "3.4.7",
                CONFIG_HASH,
                IFC_IMAGE_DIGEST
            )
        );
    }

    private BimLwV2IfcWorkerRuntimePort.Command command(
        Fixture fixture,
        BimLwV2DesiredTarget desiredTarget
    ) {
        BimLwV2SourceMaterializationPort.LocalSourceIdentity localIdentity =
            localSourceIdentity(fixture.source());
        BimLwV2IfcWorkerRuntimePort.ModelIdentity modelIdentity =
            new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
                503L,
                601L,
                18497L,
                "asset-opaque-001",
                701L,
                801L,
                901L,
                localIdentity.checksum(),
                localIdentity.sizeBytes(),
                "model/ifc"
            );
        return new BimLwV2IfcWorkerRuntimePort.Command(
            fixture.source(),
            fixture.outputRoot(),
            modelIdentity,
            desiredTarget,
            () -> { },
            localIdentity,
            BimLwV2ContainerExecutionScope.forAuthorizedRun(
                "e1test01",
                modelIdentity
            )
        );
    }

    private static BimLwV2SourceMaterializationPort.LocalSourceIdentity
        localSourceIdentity(Path source) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                source,
                BasicFileAttributes.class,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            );
            return new BimLwV2SourceMaterializationPort.LocalSourceIdentity(
                attributes.fileKey().toString(),
                attributes.size(),
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        Files.readAllBytes(source)
                    )
                )
            );
        } catch (Exception failure) {
            throw new AssertionError("failed to snapshot test source", failure);
        }
    }

    private Fixture fixture() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("attempt")
        );
        Files.setPosixFilePermissions(attemptRoot, permissions("rwx------"));
        Path cleanupMarker = attemptRoot.resolve(".bim-lw-cleanup");
        Files.writeString(
            cleanupMarker,
            HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    attemptRoot.toString().getBytes(StandardCharsets.UTF_8)
                )
            ),
            StandardCharsets.US_ASCII
        );
        Files.setPosixFilePermissions(
            cleanupMarker,
            permissions("r--------")
        );
        Path prelaunch = attemptRoot.resolve(
            BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
        );
        Files.write(
            prelaunch,
            BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(
                    attemptRoot
                )
            )
        );
        Files.setPosixFilePermissions(prelaunch, permissions("r--------"));
        String markerHash = BimLwRestrictedContainerLifecycle
            .readCleanupMarkerHash(attemptRoot);
        long uid = ((Number) Files.getAttribute(attemptRoot, "unix:uid"))
            .longValue();
        new BimLwV2LocalAttemptLaunchFence(uid, Duration.ofSeconds(1))
            .initialize(attemptRoot, markerHash);
        Path inputRoot = Files.createDirectory(attemptRoot.resolve("input"));
        Files.setPosixFilePermissions(inputRoot, permissions("rwx------"));
        Path source = inputRoot.resolve("source.ifc");
        Files.writeString(source, "ISO-10303-21;");
        Files.setPosixFilePermissions(source, permissions("r--------"));
        Path outputRoot = attemptRoot.resolve("output");
        assertThat(outputRoot).doesNotExist();
        return new Fixture(attemptRoot, source, outputRoot);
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

    private static Set<PosixFilePermission> permissions(String value) {
        return java.nio.file.attribute.PosixFilePermissions.fromString(value);
    }

    private record Fixture(
        Path attemptRoot,
        Path source,
        Path outputRoot
    ) {
    }

    @FunctionalInterface
    private interface RunFactory {
        FakeProcess start(List<String> arguments) throws Exception;
    }

    private static final class AdapterLifecycleDaemon
        implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

        private final RunFactory runFactory;
        private final CopyOnWriteArrayList<List<String>> runLaunches =
            new CopyOnWriteArrayList<>();
        private LifecycleSnapshot current;
        private boolean present;

        private AdapterLifecycleDaemon(RunFactory runFactory) {
            this.runFactory = runFactory;
        }

        @Override
        public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
        ) throws Exception {
            List<String> arguments = request.arguments();
            return switch (arguments.get(1)) {
                case "run" -> startRun(arguments);
                case "inspect" -> inspect();
                case "rm" -> remove();
                case "ps" -> FakeProcess.exited(0, new byte[0]);
                default -> throw new AssertionError(
                    "unexpected lifecycle operation " + arguments.get(1)
                );
            };
        }

        private FakeProcess startRun(List<String> arguments) throws Exception {
            runLaunches.add(List.copyOf(arguments));
            String id = Integer.toHexString(runLaunches.size()).repeat(64);
            String image = arguments.stream()
                .filter(argument -> argument.equals(IFC_IMAGE)
                    || argument.equals(FRAGMENTS_IMAGE))
                .findFirst()
                .orElseThrow();
            current = new LifecycleSnapshot(
                id,
                option(arguments, "--name="),
                image,
                label(arguments, BimLwRestrictedContainerLifecycle.EXECUTION_HASH_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.ROLE_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.PURPOSE_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.SOURCE_BINDING_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL),
                label(arguments, BimLwRestrictedContainerLifecycle.EXPECTED_IMAGE_LABEL)
            );
            present = true;
            Files.writeString(
                Path.of(option(arguments, "--cidfile=")),
                id + "\n"
            );
            return runFactory.start(arguments);
        }

        private FakeProcess inspect() {
            if (!present) return FakeProcess.exited(1, new byte[0]);
            String output = String.join(
                "\t",
                current.id(),
                "/" + current.name(),
                current.image(),
                current.executionHash(),
                current.launchNonce(),
                current.role(),
                current.purpose(),
                current.sourceBindingDigest(),
                current.cleanupMarkerHash(),
                current.expectedImageDigest()
            ) + "\n";
            return FakeProcess.exited(
                0,
                output.getBytes(StandardCharsets.UTF_8)
            );
        }

        private FakeProcess remove() {
            present = false;
            return FakeProcess.exited(0, new byte[0]);
        }

        private static String label(List<String> arguments, String key) {
            return option(arguments, "--label=" + key + "=");
        }

        private static String option(List<String> arguments, String prefix) {
            return arguments.stream()
                .filter(argument -> argument.startsWith(prefix))
                .map(argument -> argument.substring(prefix.length()))
                .findFirst()
                .orElseThrow();
        }
    }

    private record LifecycleSnapshot(
        String id,
        String name,
        String image,
        String executionHash,
        String launchNonce,
        String role,
        String purpose,
        String sourceBindingDigest,
        String cleanupMarkerHash,
        String expectedImageDigest
    ) {}

    private static final class FakeProcess
        implements BimLwRestrictedContainerProcessRunner.ManagedProcess {

        private final InputStream stdout;
        private final CompletableFuture<Integer> exitCode;
        private final boolean killAllowed;
        private final AtomicBoolean stdinClosed = new AtomicBoolean();

        private FakeProcess(byte[] stdout, int exitCode, boolean killAllowed) {
            this.stdout = new ByteArrayInputStream(stdout);
            this.exitCode = CompletableFuture.completedFuture(exitCode);
            this.killAllowed = killAllowed;
        }

        static FakeProcess exited(int exitCode, byte[] stdout) {
            return new FakeProcess(stdout, exitCode, false);
        }

        static FakeProcess failed(int exitCode, byte[] stdout) {
            return new FakeProcess(stdout, exitCode, true);
        }

        @Override
        public InputStream stdout() {
            return stdout;
        }

        @Override
        public InputStream stderr() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public CompletableFuture<Integer> exitCode() {
            return exitCode;
        }

        @Override
        public void closeStdin() throws IOException {
            stdinClosed.set(true);
        }

        @Override
        public void killTree() {
            if (!killAllowed) {
                throw new AssertionError("successful process must not be killed");
            }
        }
    }
}
