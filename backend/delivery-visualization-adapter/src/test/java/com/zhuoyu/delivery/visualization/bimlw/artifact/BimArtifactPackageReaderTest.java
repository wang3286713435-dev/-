package com.zhuoyu.delivery.visualization.bimlw.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimArtifactPackageReaderTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE_CHECKSUM = "b".repeat(64);
    private static final long SOURCE_SIZE = 123L;

    @Test
    void readsOneCompleteUnboundBimViewPackage(@TempDir Path packageRoot) throws Exception {
        writeValidPackage(packageRoot);

        VerifiedBimArtifactPackage verified = new BimArtifactPackageReader()
            .readAndVerify(
                packageRoot,
                new BimArtifactExpectedSource(SOURCE_CHECKSUM, SOURCE_SIZE)
            );

        assertThat(verified.manifestSchemaVersion()).isEqualTo("bim-lw-artifact-set/1");
        assertThat(verified.profile()).isEqualTo(BimProfile.BIM_VIEW);
        assertThat(verified.publicationState()).isEqualTo("CANDIDATE_UNBOUND");
        assertThat(verified.platformBindingRequired()).isTrue();
        byte[] manifestBytes = Files.readAllBytes(
            packageRoot.resolve("manifest.json")
        );
        assertThat(verified.manifest().checksum())
            .isEqualTo(sha256(manifestBytes));
        assertThat(verified.manifest().sizeBytes())
            .isEqualTo(manifestBytes.length);
        assertThat(verified.source().checksum()).isEqualTo(SOURCE_CHECKSUM);
        assertThat(verified.source().sizeBytes()).isEqualTo(SOURCE_SIZE);
        assertThat(verified.converter().workerBuildId())
            .isEqualTo("sha256:" + "a".repeat(64));
        assertThat(verified.componentCoverage().complete()).isTrue();
        assertThat(verified.artifacts())
            .hasSize(8)
            .extracting(VerifiedBimArtifactPackage.VerifiedArtifact::slot)
            .containsExactlyInAnyOrder(
                BimOutputSlot.FRAGMENTS_MODEL,
                BimOutputSlot.PROPERTIES,
                BimOutputSlot.RELATIONS,
                BimOutputSlot.COMPONENT_INDEX,
                BimOutputSlot.MODEL_METADATA,
                BimOutputSlot.QUALITY_REPORT,
                BimOutputSlot.THUMBNAIL_IMAGE,
                BimOutputSlot.PREVIEW_IMAGE
            );
        assertThat(verified.artifacts())
            .allSatisfy(artifact ->
                assertThat(artifact.relativePath())
                    .doesNotStartWith("/")
                    .doesNotContain("..")
            );
        assertThatThrownBy(verified.artifacts()::clear)
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsWorkerCandidateThatClaimsReady(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        manifest.put("publicationState", "READY");
        manifest.put("readyForBimView", true);
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_SELF_READY_FORBIDDEN");
    }

    @Test
    void rejectsUnsafeArtifactPath(@TempDir Path packageRoot) throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ((ObjectNode) manifest.withArray("artifacts").get(6))
            .put("path", "../thumbnail.png");
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_PATH_UNSAFE");
    }

    @Test
    void rejectsSymbolicLinkArtifact(@TempDir Path packageRoot) throws Exception {
        writeValidPackage(packageRoot);
        Path thumbnail = packageRoot.resolve("thumbnail.png");
        Path target = packageRoot.resolve("thumbnail-target.png");
        Files.move(thumbnail, target);
        Files.createSymbolicLink(thumbnail, target.getFileName());

        assertRejected(packageRoot, "BIM_ARTIFACT_FILE_UNSAFE");
    }

    @Test
    void rejectsSymbolicLinkManifest(@TempDir Path packageRoot) throws Exception {
        writeValidPackage(packageRoot);
        Path manifest = packageRoot.resolve("manifest.json");
        Path target = packageRoot.resolve("manifest-target.json");
        Files.move(manifest, target);
        Files.createSymbolicLink(manifest, target.getFileName());

        assertRejected(packageRoot, "BIM_ARTIFACT_FILE_UNSAFE");
    }

    @Test
    void rejectsArtifactContentChangedAfterManifest(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        Files.writeString(packageRoot.resolve("model.frag"), "tampered!");

        assertRejected(packageRoot, "BIM_ARTIFACT_CONTENT_MISMATCH");
    }

    @Test
    void rejectsPackageForAnotherImmutableSource(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);

        assertThatThrownBy(() -> new BimArtifactPackageReader().readAndVerify(
            packageRoot,
            new BimArtifactExpectedSource("c".repeat(64), SOURCE_SIZE)
        ))
            .isInstanceOfSatisfying(
                BimArtifactPackageVerificationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_ARTIFACT_SOURCE_MISMATCH")
            );
    }

    @Test
    void rejectsIncompleteComponentCoverage(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ((ObjectNode) manifest.get("componentCoverage")).put("complete", false);
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_COVERAGE_INCOMPLETE");
    }

    @Test
    void rejectsMissingBusinessSlot(@TempDir Path packageRoot) throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        manifest.withArray("artifacts").remove(0);
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_SLOT_SET_INVALID");
    }

    @Test
    void rejectsDuplicateBusinessSlot(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ArrayNode artifacts = manifest.withArray("artifacts");
        ((ObjectNode) artifacts.get(1)).put(
            "slot",
            artifacts.get(0).path("slot").textValue()
        );
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_PATH_UNSAFE");
    }

    @Test
    void rejectsUnknownBusinessSlotIncludingManifest(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ((ObjectNode) manifest.withArray("artifacts").get(0))
            .put("slot", "MANIFEST");
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_SLOT_SET_INVALID");
    }

    @Test
    void rejectsMimeThatDoesNotMatchSlot(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ((ObjectNode) manifest.withArray("artifacts").get(0))
            .put("mimeType", "application/octet-stream");
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_MIME_INVALID");
    }

    @Test
    void rejectsClaimedArtifactSizeThatDoesNotMatchContent(
        @TempDir Path packageRoot
    ) throws Exception {
        writeValidPackage(packageRoot);
        ObjectNode manifest = readManifest(packageRoot);
        ObjectNode artifact = (ObjectNode) manifest.withArray("artifacts").get(0);
        artifact.put("sizeBytes", artifact.path("sizeBytes").longValue() + 1L);
        writeManifest(packageRoot, manifest);

        assertRejected(packageRoot, "BIM_ARTIFACT_SIZE_MISMATCH");
    }

    @Test
    void rejectsPackageForSourceWithDifferentSize(@TempDir Path packageRoot)
        throws Exception {
        writeValidPackage(packageRoot);

        assertThatThrownBy(() -> new BimArtifactPackageReader().readAndVerify(
            packageRoot,
            new BimArtifactExpectedSource(SOURCE_CHECKSUM, SOURCE_SIZE + 1L)
        ))
            .isInstanceOfSatisfying(
                BimArtifactPackageVerificationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_ARTIFACT_SOURCE_MISMATCH")
            );
    }

    private static void writeValidPackage(Path packageRoot) throws IOException {
        Map<BimOutputSlot, ArtifactFixture> fixtures = validArtifacts();
        for (ArtifactFixture fixture : fixtures.values()) {
            Files.write(packageRoot.resolve(fixture.path()), fixture.content());
        }

        ObjectNode manifest = JSON.createObjectNode();
        manifest.put("manifestSchemaVersion", "bim-lw-artifact-set/1");
        manifest.put("checksumAlgorithm", "SHA-256");
        manifest.put("profile", "BIM_VIEW");
        manifest.put("publicationState", "CANDIDATE_UNBOUND");
        manifest.put("readyForThumbnail", true);
        manifest.put("readyForQuick3d", true);
        manifest.put("readyForBimView", false);
        ObjectNode binding = manifest.putObject("binding");
        binding.put("state", "UNBOUND_CANDIDATE");
        binding.putNull("revisionId");
        binding.putNull("artifactSetId");
        ObjectNode converter = manifest.putObject("converter");
        converter.put("name", "THAT_OPEN_FRAGMENTS");
        converter.put("version", "3.4.7");
        converter.put("webIfcVersion", "0.0.77");
        converter.put("workerBuildId", "sha256:" + "a".repeat(64));
        ObjectNode config = manifest.putObject("config");
        config.put("hash", sha256("{}\n".getBytes(StandardCharsets.UTF_8)));
        config.putObject("parameters");
        ObjectNode source = manifest.putObject("source");
        source.put("format", "IFC");
        source.put("ifcSchema", "IFC4");
        source.put("checksum", SOURCE_CHECKSUM);
        source.put("sizeBytes", SOURCE_SIZE);
        ObjectNode coverage = manifest.putObject("componentCoverage");
        coverage.put("complete", true);
        coverage.put("sourceGeometryComponents", 2);
        coverage.put("expectedGeometryComponents", 2);
        coverage.put("mappedGeometryComponents", 2);
        coverage.put("excludedNonPickableComponents", 0);
        coverage.put("exclusionPolicy", "IFC_VOID_FEATURES_V1");
        coverage.putArray("excludedComponents");
        coverage.put("evidenceSource", "IFCOPENSHELL");
        ArrayNode artifacts = manifest.putArray("artifacts");
        fixtures.forEach((slot, fixture) -> {
            ObjectNode artifact = artifacts.addObject();
            artifact.put("slot", slot.name());
            artifact.put("path", fixture.path());
            artifact.put("mimeType", fixture.mimeType());
            artifact.put("checksum", sha256(fixture.content()));
            artifact.put("sizeBytes", fixture.content().length);
        });
        JSON.writerWithDefaultPrettyPrinter()
            .writeValue(packageRoot.resolve("manifest.json").toFile(), manifest);
    }

    private static ObjectNode readManifest(Path packageRoot) throws IOException {
        return (ObjectNode) JSON.readTree(
            packageRoot.resolve("manifest.json").toFile()
        );
    }

    private static void writeManifest(Path packageRoot, ObjectNode manifest)
        throws IOException {
        JSON.writerWithDefaultPrettyPrinter()
            .writeValue(packageRoot.resolve("manifest.json").toFile(), manifest);
    }

    private static void assertRejected(Path packageRoot, String expectedCode) {
        assertThatThrownBy(() -> new BimArtifactPackageReader().readAndVerify(
            packageRoot,
            new BimArtifactExpectedSource(SOURCE_CHECKSUM, SOURCE_SIZE)
        ))
            .isInstanceOfSatisfying(
                BimArtifactPackageVerificationException.class,
                error -> assertThat(error.code()).isEqualTo(expectedCode)
            );
    }

    private static Map<BimOutputSlot, ArtifactFixture> validArtifacts() {
        Map<BimOutputSlot, ArtifactFixture> artifacts = new LinkedHashMap<>();
        artifacts.put(BimOutputSlot.FRAGMENTS_MODEL, fixture(
            "model.frag", "application/vnd.zhuoyu.bim.fragments", "fragments"
        ));
        artifacts.put(BimOutputSlot.PROPERTIES, fixture(
            "properties.json", "application/json", "{\"records\":[]}"
        ));
        artifacts.put(BimOutputSlot.RELATIONS, fixture(
            "relations.json", "application/json", "{\"relations\":[]}"
        ));
        artifacts.put(BimOutputSlot.COMPONENT_INDEX, fixture(
            "component-index.json", "application/json", "{\"components\":[]}"
        ));
        artifacts.put(BimOutputSlot.MODEL_METADATA, fixture(
            "model-metadata.json", "application/json", "{\"ifcSchema\":\"IFC4\"}"
        ));
        artifacts.put(BimOutputSlot.QUALITY_REPORT, fixture(
            "quality-report.json", "application/json", "{\"status\":\"PASS\"}"
        ));
        artifacts.put(BimOutputSlot.THUMBNAIL_IMAGE, fixture(
            "thumbnail.png", "image/png", "thumbnail"
        ));
        artifacts.put(BimOutputSlot.PREVIEW_IMAGE, fixture(
            "preview.png", "image/png", "preview"
        ));
        return artifacts;
    }

    private static ArtifactFixture fixture(String path, String mimeType, String content) {
        return new ArtifactFixture(path, mimeType, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record ArtifactFixture(String path, String mimeType, byte[] content) {
    }
}
