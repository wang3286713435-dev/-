package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Opt-in E1 proof that the production command builders regenerate both exact
 * objectified IFC fixtures inside one current-run, rootless-Podman tree.
 *
 * <p>The test is skipped only when {@code BIM_LW_LIVE_RUN_ID} is absent. Once
 * a run ID is supplied, every other input is mandatory and must be an exact,
 * non-symlink path below {@code /tmp/bim-lw2-e1-&lt;runId&gt;}. The test has no
 * database or object-store capability.</p>
 */
class RestrictedBimLwV2LiveIfcRuntimeIntegrationTest {

    private static final Set<String> EXPECTED_IFCOPENSHELL_FAILURE_IDS = Set.of(
        "3i9FQNKqTCcQpou3Xpxu60",
        "3i9FQNKqTCcQpou3Xpxu4f",
        "3i9FQNKqTCcQpou3Xpxu4i",
        "3i9FQNKqTCcQpou3Xpxu4C",
        "3i9FQNKqTCcQpou3Xpxvj_",
        "3i9FQNKqTCcQpou3XpxvjU",
        "3i9FQNKqTCcQpou3XpxvbM",
        "3i9FQNKqTCcQpou3XpxvXV",
        "3i9FQNKqTCcQpou3XpxvSM",
        "3i9FQNKqTCcQpou3XpxvQ3",
        "3i9FQNKqTCcQpou3XpxvPa",
        "3i9FQNKqTCcQpou3XpxvCA",
        "3i9FQNKqTCcQpou3XpxvAe",
        "3i9FQNKqTCcQpou3XpxvBr",
        "3i9FQNKqTCcQpou3Xpxv6M",
        "3i9FQNKqTCcQpou3Xpxv7b",
        "3i9FQNKqTCcQpou3Xpxv7q",
        "3i9FQNKqTCcQpou3Xpxv73",
        "3i9FQNKqTCcQpou3XpxwtC",
        "3i9FQNKqTCcQpou3XpxwZe"
    );

    @ParameterizedTest(name = "regenerates current-run IFC {0}")
    @MethodSource("fixtures")
    void createsEightBusinessArtifactsAndOutOfBandManifest(Fixture fixture)
        throws Exception {
        LiveConfiguration configuration = configuration(fixture);
        Path attemptRoot = configuration.runRoot()
            .resolve("attempts")
            .resolve(Long.toString(fixture.fileId()));
        Path source = configuration.source();
        assertThat(source).isEqualTo(attemptRoot.resolve("input/source.ifc"));
        assertThat(Files.getPosixFilePermissions(source))
            .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ);
        String sourceChecksum = sha256(source);
        long sourceSize = Files.size(source);
        assertThat(sourceChecksum).isEqualTo(fixture.sourceChecksum());
        assertThat(sourceSize).isEqualTo(fixture.sourceSizeBytes());

        Path outputRoot = attemptRoot.resolve("output");
        Path expectedPackageRoot = outputRoot.resolve(
            "fragments-candidate-stage/candidate-package"
        );
        assertThat(outputRoot).doesNotExist();
        Path runtimeHome = privateDirectory(
            attemptRoot.resolve("runtime-home")
        );
        Path xdgRuntime = privateDirectory(
            attemptRoot.resolve("xdg-runtime")
        );
        BimFragmentsProbeHostRuntimeIdentity hostIdentity =
            new BimFragmentsProbeHostRuntimeIdentity(
                unixId(configuration.runRoot(), "unix:uid"),
                unixId(configuration.runRoot(), "unix:gid"),
                runtimeHome,
                xdgRuntime
            );
        IfcOpenShellEvidenceContainerCommandBuilder evidenceBuilder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                configuration.runtimeExecutable(),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                configuration.ifcImage(),
                configuration.ifcBuild(),
                hostIdentity
            );
        BimFragmentsCandidateContainerCommandBuilder candidateBuilder =
            new BimFragmentsCandidateContainerCommandBuilder(
                configuration.runtimeExecutable(),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                configuration.fragmentsImage(),
                configuration.fragmentsBuild(),
                hostIdentity
            );
        BimLwV2DesiredTarget desiredTarget = new BimLwV2DesiredTarget(
            candidateBuilder.workerBuildId(),
            candidateBuilder.converterVersion(),
            BimLwV2OpenIfcConfigIdentity.configHash(
                evidenceBuilder.converterVersion(),
                evidenceBuilder.workerBuildId(),
                evidenceBuilder.imageDigest()
            ),
            evidenceBuilder.imageDigest()
        );
        RestrictedBimLwV2IfcWorkerRuntimeAdapter runtime =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                evidenceBuilder,
                candidateBuilder,
                new BimLwRestrictedContainerProcessRunner(
                    hostIdentity,
                    Duration.ofMinutes(30)
                ),
                snapshot -> {
                    throw new AssertionError(
                        "publication, not candidate generation, owns the probe"
                    );
                }
            );

        BimLwV2IfcWorkerRuntimePort.ModelIdentity modelIdentity =
            new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
                505L,
                fixture.fileId(),
                fixture.fileId(),
                "live-ifc-" + fixture.fileId(),
                fixture.sourceObjectVersionId(),
                fixture.sourceObjectVersionId(),
                fixture.sourceObjectVersionId(),
                sourceChecksum,
                sourceSize,
                "model/ifc"
            );
        BimLwV2IfcWorkerRuntimePort.Command command =
            new BimLwV2IfcWorkerRuntimePort.Command(
                source,
                outputRoot,
                modelIdentity,
                desiredTarget,
                () -> {},
                localSourceIdentity(source, sourceSize, sourceChecksum),
                BimLwV2ContainerExecutionScope.forAuthorizedRun(
                    configuration.runId(),
                    modelIdentity
                )
            );
        BimLwV2IfcWorkerRuntimePort.CandidateResult result = runtime.execute(
            command
        );

        assertThat(result.packageRoot()).isEqualTo(expectedPackageRoot);
        assertExactNonLinkPath(result.packageRoot(), expectedPackageRoot);
        VerifiedBimArtifactPackage verified = new BimArtifactPackageReader()
            .readAndVerify(
                result.packageRoot(),
                new BimArtifactExpectedSource(sourceChecksum, sourceSize)
            );
        assertCommonPackageEvidence(
            fixture,
            configuration,
            desiredTarget,
            result.packageRoot(),
            verified
        );
        if (fixture.fileId() == 18_497L) {
            assert18497Evidence(
                attemptRoot,
                configuration,
                desiredTarget,
                result.packageRoot()
            );
        }
        Map<String, String> firstPackage = packageDigests(result.packageRoot());

        deleteExactOutputRoot(outputRoot, attemptRoot);
        BimLwV2IfcWorkerRuntimePort.CandidateResult repeated = runtime.execute(
            command
        );
        assertThat(repeated.packageRoot()).isEqualTo(expectedPackageRoot);
        VerifiedBimArtifactPackage repeatedVerified =
            new BimArtifactPackageReader().readAndVerify(
                repeated.packageRoot(),
                new BimArtifactExpectedSource(sourceChecksum, sourceSize)
            );
        assertCommonPackageEvidence(
            fixture,
            configuration,
            desiredTarget,
            repeated.packageRoot(),
            repeatedVerified
        );
        assertThat(packageDigests(repeated.packageRoot()))
            .as("each exact IFC must produce the same nine-file package twice")
            .containsExactlyEntriesOf(firstPackage);
    }

    private static Map<String, String> packageDigests(Path packageRoot)
        throws Exception {
        Map<String, String> result = new TreeMap<>();
        try (var entries = Files.list(packageRoot)) {
            for (Path entry : entries.sorted().toList()) {
                assertThat(entry).isRegularFile();
                assertThat(Files.isSymbolicLink(entry)).isFalse();
                result.put(entry.getFileName().toString(), sha256(entry));
            }
        }
        assertThat(result).hasSize(9);
        return Map.copyOf(result);
    }

    private static void deleteExactOutputRoot(
        Path outputRoot,
        Path attemptRoot
    ) throws Exception {
        assertThat(outputRoot).isEqualTo(attemptRoot.resolve("output"));
        assertThat(Files.isSymbolicLink(outputRoot)).isFalse();
        assertThat(outputRoot.toRealPath()).isEqualTo(outputRoot);
        Files.walkFileTree(
            outputRoot,
            new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attributes
                ) throws java.io.IOException {
                    if (attributes.isSymbolicLink()) {
                        throw new java.io.IOException("output link refused");
                    }
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(
                    Path directory,
                    java.io.IOException failure
                ) throws java.io.IOException {
                    if (failure != null) throw failure;
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            }
        );
        assertThat(outputRoot).doesNotExist();
    }

    private static void assertCommonPackageEvidence(
        Fixture fixture,
        LiveConfiguration configuration,
        BimLwV2DesiredTarget desiredTarget,
        Path packageRoot,
        VerifiedBimArtifactPackage verified
    ) throws Exception {
        assertThat(verified.profile()).isEqualTo(BimProfile.BIM_VIEW);
        assertThat(verified.converter().workerBuildId())
            .isEqualTo(configuration.fragmentsBuild());
        assertThat(verified.source().checksum())
            .isEqualTo(fixture.sourceChecksum());
        assertThat(verified.source().sizeBytes())
            .isEqualTo(fixture.sourceSizeBytes());
        assertThat(verified.componentCoverage().complete()).isTrue();
        assertThat(verified.componentCoverage().mappedGeometryComponents())
            .isEqualTo(fixture.mappedGeometryComponents());
        assertThat(verified.artifacts())
            .hasSize(8)
            .extracting(VerifiedBimArtifactPackage.VerifiedArtifact::slot)
            .containsExactlyInAnyOrder(
                BimOutputSlot.THUMBNAIL_IMAGE,
                BimOutputSlot.PREVIEW_IMAGE,
                BimOutputSlot.FRAGMENTS_MODEL,
                BimOutputSlot.PROPERTIES,
                BimOutputSlot.RELATIONS,
                BimOutputSlot.COMPONENT_INDEX,
                BimOutputSlot.MODEL_METADATA,
                BimOutputSlot.QUALITY_REPORT
            );
        assertThat(verified.artifacts())
            .extracting(VerifiedBimArtifactPackage.VerifiedArtifact::relativePath)
            .doesNotContain("manifest.json");
        try (var files = Files.list(packageRoot)) {
            assertThat(files.filter(Files::isRegularFile).count()).isEqualTo(9L);
        }
        assertThat(ImageIO.read(packageRoot.resolve("thumbnail.png").toFile()))
            .satisfies(image -> {
                assertThat(image.getWidth()).isEqualTo(512);
                assertThat(image.getHeight()).isEqualTo(512);
            });
        assertThat(ImageIO.read(packageRoot.resolve("preview.png").toFile()))
            .satisfies(image -> {
                assertThat(image.getWidth()).isEqualTo(1600);
                assertThat(image.getHeight()).isEqualTo(900);
            });
        JsonNode quality = new ObjectMapper().readTree(
            packageRoot.resolve("quality-report.json").toFile()
        );
        JsonNode manifest = new ObjectMapper().readTree(
            packageRoot.resolve("manifest.json").toFile()
        );
        assertThat(
            quality.path("geometry").path("triangleCount").longValue()
        ).isEqualTo(fixture.triangleCount());
        assertThat(manifest.path("config").path("hash").textValue())
            .isEqualTo(desiredTarget.configDigest());
    }

    private static void assert18497Evidence(
        Path attemptRoot,
        LiveConfiguration configuration,
        BimLwV2DesiredTarget desiredTarget,
        Path packageRoot
    ) throws Exception {
        Path evidence = attemptRoot.resolve(
            "output/ifc-evidence-stage/evidence"
        );
        try (var entries = Files.list(evidence)) {
            assertThat(
                entries
                    .map(path -> path.getFileName().toString())
                    .collect(java.util.stream.Collectors.toSet())
            ).containsExactlyInAnyOrder(
                "manifest.json",
                "model-metadata.json",
                "component-index.json",
                "quality-report.json"
            );
        }
        ObjectMapper json = new ObjectMapper();
        JsonNode evidenceQuality = json.readTree(
            evidence.resolve("quality-report.json").toFile()
        );
        JsonNode evidenceMetadata = json.readTree(
            evidence.resolve("model-metadata.json").toFile()
        );
        JsonNode evidenceComponents = json.readTree(
            evidence.resolve("component-index.json").toFile()
        );
        JsonNode finalQuality = json.readTree(
            packageRoot.resolve("quality-report.json").toFile()
        );
        JsonNode finalManifest = json.readTree(
            packageRoot.resolve("manifest.json").toFile()
        );
        assertThat(evidenceQuality.path("status").textValue()).isEqualTo("WARN");
        assertThat(evidenceQuality.path("geometryComplete").booleanValue())
            .isFalse();
        assertThat(evidenceQuality.path("geometryFailureCount").intValue())
            .isEqualTo(20);
        assertThat(evidenceMetadata.path("componentCount").longValue())
            .isEqualTo(14_664L);
        assertThat(
            evidenceMetadata.path("geometricComponentCount").longValue()
        ).isEqualTo(5_647L);
        assertThat(
            evidenceMetadata.path("nonMeshRepresentationCount").longValue()
        ).isEqualTo(7L);
        assertThat(evidenceComponents.path("components").size())
            .isEqualTo(14_664);
        assertThat(textSet(evidenceQuality.path("geometryFailureIds")))
            .isEqualTo(EXPECTED_IFCOPENSHELL_FAILURE_IDS);
        assertThat(textSet(evidenceQuality.path("geometryFailureIds")))
            .isEqualTo(textSet(
                evidenceQuality.path("meshRepresentationGeometryFailureIds")
            ));
        assertThat(finalQuality.path("verificationMode").textValue())
            .isEqualTo("IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1");
        assertThat(
            finalQuality.path("ifcOpenShellGeometryComplete").booleanValue()
        ).isFalse();
        assertThat(
            finalQuality.path("fragmentsGeometryComplete").booleanValue()
        ).isTrue();
        assertThat(finalQuality.path("recoveredGeometryComponents").intValue())
            .isEqualTo(20);
        assertThat(textSet(
            finalQuality.path("recoveredGeometryComponentIds")
        )).isEqualTo(EXPECTED_IFCOPENSHELL_FAILURE_IDS);
        JsonNode analysisProvenance = finalQuality.path("analysisProvenance");
        assertThat(
            analysisProvenance.path("converter").path("name").textValue()
        ).isEqualTo("IFCOPENSHELL");
        assertThat(
            analysisProvenance.path("converter")
                .path("workerBuildId")
                .textValue()
        ).isEqualTo(configuration.ifcBuild());
        assertThat(
            analysisProvenance.path("evidenceBundleChecksum").textValue()
        ).matches("[0-9a-f]{64}");
        JsonNode configuredAnalysis = finalManifest.path("config")
            .path("parameters")
            .path("ifcAnalysis");
        assertThat(finalManifest.path("config").path("hash").textValue())
            .isEqualTo(desiredTarget.configDigest());
        assertThat(
            configuredAnalysis.path("converter")
                .path("workerBuildId")
                .textValue()
        ).isEqualTo(configuration.ifcBuild());
        assertThat(configuredAnalysis.has("evidenceBundleChecksum")).isFalse();
    }

    private static LiveConfiguration configuration(Fixture fixture)
        throws Exception {
        String runId = System.getenv("BIM_LW_LIVE_RUN_ID");
        Assumptions.assumeTrue(
            runId != null,
            "NOT_PROVISIONED: BIM_LW_LIVE_RUN_ID is absent"
        );
        if (!runId.matches("[a-z0-9]{6,12}")) {
            throw new IllegalStateException("BIM_LW_LIVE_RUN_ID is invalid");
        }
        String rootValue = requiredVariable("BIM_LW_LIVE_RUN_ROOT");
        Path suppliedRoot = Path.of(rootValue);
        Path expectedRoot = Path.of("/tmp")
            .toRealPath()
            .resolve("bim-lw2-e1-" + runId);
        Path runRoot = exactExistingPath(suppliedRoot, true);
        if (!runRoot.equals(expectedRoot)) {
            throw new IllegalStateException("live run root is not current-run owned");
        }
        assertThat(Files.getPosixFilePermissions(runRoot)).containsExactlyInAnyOrder(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );

        Path expectedSource = runRoot.resolve(
            "attempts/" + fixture.fileId() + "/input/source.ifc"
        );
        Path source = exactExistingPath(
            Path.of(requiredVariable(fixture.sourceVariable())),
            false
        );
        if (!source.equals(expectedSource)) {
            throw new IllegalStateException("live source is not current-run owned");
        }
        Path runtime = exactExistingPath(
            Path.of(requiredVariable("BIM_LW_LIVE_CONTAINER_RUNTIME")),
            false
        );
        if (!Files.isExecutable(runtime)) {
            throw new IllegalStateException("rootless runtime is not executable");
        }
        if (!"PODMAN_ROOTLESS".equals(
            requiredVariable("BIM_LW_LIVE_RUNTIME_KIND")
        )) {
            throw new IllegalStateException("live runtime must be PODMAN_ROOTLESS");
        }
        String ifcImage = requiredVariable("BIM_LW_LIVE_IFC_IMAGE");
        String fragmentsImage = requiredVariable("BIM_LW_LIVE_FRAGMENTS_IMAGE");
        String fragmentsBuild = imageDigest(fragmentsImage);
        if (imageDigest(ifcImage) == null || fragmentsBuild == null) {
            throw new IllegalStateException("live images must be digest pinned");
        }
        return new LiveConfiguration(
            runId,
            runRoot,
            source,
            runtime,
            ifcImage,
            requiredVariable("BIM_LW_LIVE_IFC_BUILD"),
            fragmentsImage,
            fragmentsBuild
        );
    }

    private static Path exactExistingPath(Path supplied, boolean directory)
        throws Exception {
        if (
            !supplied.isAbsolute()
                || !supplied.normalize().equals(supplied)
                || Files.isSymbolicLink(supplied)
                || (directory
                    ? !Files.isDirectory(supplied, LinkOption.NOFOLLOW_LINKS)
                    : !Files.isRegularFile(supplied, LinkOption.NOFOLLOW_LINKS))
        ) {
            throw new IllegalStateException("live path is not exact and non-link");
        }
        Path real = supplied.toRealPath();
        if (!real.equals(supplied)) {
            throw new IllegalStateException("live path traverses a symbolic link");
        }
        return real;
    }

    private static void assertExactNonLinkPath(Path actual, Path expected)
        throws Exception {
        assertThat(actual).isEqualTo(expected);
        assertThat(Files.isSymbolicLink(actual)).isFalse();
        assertThat(actual.toRealPath()).isEqualTo(actual);
    }

    private static Stream<Fixture> fixtures() {
        return Stream.of(
            new Fixture(
                18_497L,
                11_458L,
                "BIM_LW_LIVE_IFC_SOURCE_18497",
                "77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1",
                34_639_036L,
                5_667L,
                1_572_662L
            ),
            new Fixture(
                18_498L,
                11_459L,
                "BIM_LW_LIVE_IFC_SOURCE_18498",
                "c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9",
                35_589_609L,
                5_749L,
                1_626_892L
            )
        );
    }

    private static String variable(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requiredVariable(String name) {
        String value = variable(name);
        if (value == null) {
            throw new IllegalStateException(name + " is required for E1");
        }
        return value;
    }

    private static String imageDigest(String imageReference) {
        if (imageReference == null) return null;
        int separator = imageReference.lastIndexOf('@');
        String digest = separator < 0 ? "" : imageReference.substring(separator + 1);
        return digest.matches("sha256:[a-f0-9]{64}") ? digest : null;
    }

    private static BimLwV2SourceMaterializationPort.LocalSourceIdentity
        localSourceIdentity(
            Path source,
            long sourceSize,
            String sourceChecksum
        ) throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(
            source,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (attributes.fileKey() == null || attributes.size() != sourceSize) {
            throw new IllegalStateException(
                "live source local identity is unavailable"
            );
        }
        return new BimLwV2SourceMaterializationPort.LocalSourceIdentity(
            attributes.fileKey().toString(),
            sourceSize,
            sourceChecksum
        );
    }

    private static Path privateDirectory(Path path) throws Exception {
        Path directory = Files.createDirectory(path);
        Files.setPosixFilePermissions(
            directory,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            )
        );
        return directory;
    }

    private static long unixId(Path path, String attribute) throws Exception {
        return ((Number) Files.getAttribute(path, attribute)).longValue();
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Set<String> textSet(JsonNode values) {
        Set<String> result = new HashSet<>();
        values.forEach(value -> result.add(value.textValue()));
        return Set.copyOf(result);
    }

    private record Fixture(
        long fileId,
        long sourceObjectVersionId,
        String sourceVariable,
        String sourceChecksum,
        long sourceSizeBytes,
        long mappedGeometryComponents,
        long triangleCount
    ) {
        @Override
        public String toString() {
            return Long.toString(fileId);
        }
    }

    private record LiveConfiguration(
        String runId,
        Path runRoot,
        Path source,
        Path runtimeExecutable,
        String ifcImage,
        String ifcBuild,
        String fragmentsImage,
        String fragmentsBuild
    ) {}
}
