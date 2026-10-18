package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimArtifactManifestV2ContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void productionManifestLocksExactEightPayloadSlotsAndKeepsReadinessOutOfManifest()
        throws Exception {
        BimArtifactManifestV2 manifest = manifest(payloads());

        assertThat(manifest.manifestSchemaVersion())
            .isEqualTo("bim-lw-artifact-set/2");
        assertThat(manifest.payloads())
            .extracting(BimArtifactManifestV2.Payload::slot)
            .containsExactlyElementsOf(BimArtifactPayloadSlot.requiredSlots());
        assertThat(BimArtifactPayloadSlot.values())
            .containsExactlyElementsOf(BimArtifactPayloadSlot.requiredSlots());

        JsonNode json = objectMapper.readTree(
            objectMapper.writeValueAsString(manifest)
        );
        assertThat(json.path("manifestSchemaVersion").asText())
            .isEqualTo("bim-lw-artifact-set/2");
        assertThat(json.path("payloads").size()).isEqualTo(8);
        assertThat(json.toString())
            .doesNotContain(
                "MANIFEST",
                "publicationState",
                "readyForThumbnail",
                "readyForQuick3d",
                "readyForBimView",
                "visualReady",
                "collabReady"
            );
    }

    @Test
    void bindingCarriesCanonicalAssetIdentityAlongsideFileAndRevision() {
        assertThat(Arrays.stream(
            BimArtifactManifestV2.Binding.class.getRecordComponents()
        ).map(component -> component.getName()))
            .containsExactly(
                "projectId",
                "modelId",
                "canonicalAssetUuid",
                "fileId",
                "revisionId"
            );
    }

    @Test
    void rejectsManifestWithOneMissingPayloadSlot() {
        List<BimArtifactManifestV2.Payload> incomplete = payloads().subList(0, 7);

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(incomplete))
            .withMessageContaining("missing")
            .withMessageContaining("PREVIEW_IMAGE");
    }

    @Test
    void rejectsManifestWithDuplicatePayloadSlot() {
        List<BimArtifactManifestV2.Payload> duplicated = new ArrayList<>(payloads());
        duplicated.add(duplicated.getFirst());

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(duplicated))
            .withMessageContaining("duplicate")
            .withMessageContaining("FRAGMENTS_MODEL");
    }

    @Test
    void rejectsOneOpaqueArtifactBeingReusedForTwoDifferentSlots() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload first = payloads.getFirst();
        BimArtifactManifestV2.Payload second = payloads.get(1);
        payloads.set(1, new BimArtifactManifestV2.Payload(
            second.slot(),
            first.artifactRef(),
            second.checksum(),
            second.sizeBytes(),
            second.mimeType(),
            second.bindingNeutral()
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("duplicate artifactRef");
    }

    @Test
    void rejectsPayloadThatIsNotBindingNeutral() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload original = payloads.getFirst();
        payloads.set(0, new BimArtifactManifestV2.Payload(
            original.slot(),
            original.artifactRef(),
            original.checksum(),
            original.sizeBytes(),
            original.mimeType(),
            false
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("bindingNeutral")
            .withMessageContaining("FRAGMENTS_MODEL");
    }

    @Test
    void rejectsPhysicalStorageCoordinatesInsteadOfOpaqueArtifactRef() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload original = payloads.getFirst();
        payloads.set(0, new BimArtifactManifestV2.Payload(
            original.slot(),
            "s3://company-models/project/model.frag",
            original.checksum(),
            original.sizeBytes(),
            original.mimeType(),
            original.bindingNeutral()
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("artifactRef")
            .withMessageContaining("opaque");
    }

    @Test
    void rejectsPayloadWithoutCanonicalSha256Checksum() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload original = payloads.getFirst();
        payloads.set(0, new BimArtifactManifestV2.Payload(
            original.slot(),
            original.artifactRef(),
            "not-a-sha256",
            original.sizeBytes(),
            original.mimeType(),
            original.bindingNeutral()
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("checksum")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsPayloadWhoseMimeTypeDoesNotMatchItsFrozenSlot() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload original = payloads.getFirst();
        payloads.set(0, new BimArtifactManifestV2.Payload(
            original.slot(),
            original.artifactRef(),
            original.checksum(),
            original.sizeBytes(),
            "application/json",
            original.bindingNeutral()
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("mimeType")
            .withMessageContaining("FRAGMENTS_MODEL");
    }

    @Test
    void rejectsEmptyOrNegativePayloadSize() {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>(payloads());
        BimArtifactManifestV2.Payload original = payloads.getFirst();
        payloads.set(0, new BimArtifactManifestV2.Payload(
            original.slot(),
            original.artifactRef(),
            original.checksum(),
            0L,
            original.mimeType(),
            original.bindingNeutral()
        ));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads))
            .withMessageContaining("sizeBytes")
            .withMessageContaining("FRAGMENTS_MODEL");
    }

    @Test
    void rejectsNonCanonicalPayloadOrderSoDigestsStayDeterministic() {
        List<BimArtifactManifestV2.Payload> reversed = new ArrayList<>(payloads());
        Collections.reverse(reversed);

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(reversed))
            .withMessageContaining("canonical slot order");
    }

    @Test
    void rejectsSourceBindingWithoutCanonicalChecksum() {
        BimArtifactManifestV2.Source invalid = new BimArtifactManifestV2.Source(
            "source-version-42",
            "not-a-sha256",
            1024L
        );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads(), invalid))
            .withMessageContaining("source.checksum")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsSourceBindingWithoutPositiveSize() {
        BimArtifactManifestV2.Source invalid = new BimArtifactManifestV2.Source(
            "source-version-42",
            sha('a'),
            0L
        );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(payloads(), invalid))
            .withMessageContaining("source.sizeBytes")
            .withMessageContaining("positive");
    }

    @Test
    void rejectsNonCanonicalConfigurationAndPackageDigests() {
        BimArtifactManifestV2.Source source = new BimArtifactManifestV2.Source(
            "source-version-42",
            sha('a'),
            1024L
        );

        assertInvalidDigest(source, "configHash", "bad", sha('c'), sha('d'), sha('e'));
        assertInvalidDigest(source, "payloadSetDigest", sha('b'), "bad", sha('d'), sha('e'));
        assertInvalidDigest(source, "bindingManifestDigest", sha('b'), sha('c'), "bad", sha('e'));
        assertInvalidDigest(source, "artifactSetDigest", sha('b'), sha('c'), sha('d'), "bad");
    }

    @Test
    void rejectsBlankImmutableBusinessAndConverterIdentity() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimArtifactManifestV2.Binding(
                " ",
                "model-18497",
                "asset-uuid-01",
                "file-78221",
                "revision-7"
            ))
            .withMessageContaining("projectId");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimArtifactManifestV2.Source(
                " ",
                sha('a'),
                1024L
            ))
            .withMessageContaining("sourceObjectVersionId");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimArtifactManifestV2.Converter(
                " ",
                "3.4.7",
                "worker-build-0123456789abcdef"
            ))
            .withMessageContaining("converter.name");
    }

    private static BimArtifactManifestV2 manifest(
        List<BimArtifactManifestV2.Payload> payloads
    ) {
        return manifest(
            payloads,
            new BimArtifactManifestV2.Source(
                "source-version-42",
                sha('a'),
                1024L
            )
        );
    }

    private static BimArtifactManifestV2 manifest(
        List<BimArtifactManifestV2.Payload> payloads,
        BimArtifactManifestV2.Source source
    ) {
        return manifest(
            payloads,
            source,
            sha('b'),
            sha('c'),
            sha('d'),
            sha('e')
        );
    }

    private static BimArtifactManifestV2 manifest(
        List<BimArtifactManifestV2.Payload> payloads,
        BimArtifactManifestV2.Source source,
        String configHash,
        String payloadSetDigest,
        String bindingManifestDigest,
        String artifactSetDigest
    ) {
        return new BimArtifactManifestV2(
            BimArtifactManifestV2.SCHEMA_VERSION,
            new BimArtifactManifestV2.Binding(
                "project-503",
                "model-18497",
                "asset-uuid-01",
                "file-78221",
                "revision-7"
            ),
            source,
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS",
                "3.4.7",
                "worker-build-0123456789abcdef"
            ),
            configHash,
            payloads,
            payloadSetDigest,
            bindingManifestDigest,
            artifactSetDigest
        );
    }

    private static List<BimArtifactManifestV2.Payload> payloads() {
        return BimArtifactPayloadSlot.requiredSlots().stream()
            .map(slot -> new BimArtifactManifestV2.Payload(
                slot,
                "bimart_" + sha((char) ('0' + slot.ordinal())),
                sha((char) ('1' + slot.ordinal())),
                128L + slot.ordinal(),
                slot.defaultMimeType(),
                true
            ))
            .toList();
    }

    private static void assertInvalidDigest(
        BimArtifactManifestV2.Source source,
        String fieldName,
        String configHash,
        String payloadSetDigest,
        String bindingManifestDigest,
        String artifactSetDigest
    ) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(
                payloads(),
                source,
                configHash,
                payloadSetDigest,
                bindingManifestDigest,
                artifactSetDigest
            ))
            .withMessageContaining(fieldName)
            .withMessageContaining("SHA-256");
    }

    private static String sha(char value) {
        return String.valueOf(value).repeat(64);
    }
}
