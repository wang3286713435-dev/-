package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimArtifactDigestV3ContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void keepsFrozenV2JsonReadableWithoutPhysicalSourceFields() throws Exception {
        String json = JSON.writeValueAsString(v2Manifest());

        assertThat(json).doesNotContain("storageObjectId");
        assertThat(json).doesNotContain("physicalObjectVersionId");
        var jsonTree = JSON.readTree(json);
        List<String> rootFields = new ArrayList<>();
        jsonTree.fieldNames().forEachRemaining(rootFields::add);
        assertThat(rootFields).containsExactly(
                "manifestSchemaVersion",
                "binding",
                "source",
                "converter",
                "configHash",
                "payloads",
                "payloadSetDigest",
                "bindingManifestDigest",
                "artifactSetDigest"
            );
        assertThat(jsonTree.required("source").toString()).isEqualTo(
            "{\"sourceObjectVersionId\":\"source-version-42\","
                + "\"checksum\":\"" + sha('a') + "\",\"sizeBytes\":4096}"
        );
        String historicalSourceJson = """
            {"sourceObjectVersionId":"source-version-42",\
             "checksum":"%s","sizeBytes":4096}
            """.formatted(sha('a'));
        assertThat(JSON.readValue(
            historicalSourceJson,
            BimArtifactManifestV2.Source.class
        )).isEqualTo(new BimArtifactManifestV2.Source(
            "source-version-42",
            sha('a'),
            4096L
        ));
        BimArtifactManifestV2 decoded = JSON.readValue(
            json,
            BimArtifactManifestV2.class
        );

        assertThat(decoded.manifestSchemaVersion())
            .isEqualTo(BimArtifactManifestV2.SCHEMA_VERSION);
        assertThat(decoded.source().storageObjectId()).isNull();
        assertThat(decoded.source().physicalObjectVersionId()).isNull();
        assertThat(BimArtifactDigestV2.verify(decoded))
            .isEqualTo(BimArtifactDigestV2.compute(decoded));
    }

    @Test
    void v3DigestBindsStorageObjectAndPhysicalObjectVersion() {
        BimArtifactManifestV2 first = v3Manifest(
            "storage-object-99",
            "physical-version-1"
        );
        BimArtifactManifestV2 changedStorage = v3Manifest(
            "storage-object-100",
            "physical-version-1"
        );
        BimArtifactManifestV2 changedPhysical = v3Manifest(
            "storage-object-99",
            "physical-version-2"
        );

        BimArtifactDigestV3.Digests firstDigests =
            BimArtifactDigestV3.compute(first);
        assertThat(BimArtifactDigestV3.compute(changedStorage)
            .bindingManifestDigest()).isNotEqualTo(
                firstDigests.bindingManifestDigest()
            );
        assertThat(BimArtifactDigestV3.compute(changedStorage)
            .artifactSetDigest()).isNotEqualTo(
                firstDigests.artifactSetDigest()
            );
        assertThat(BimArtifactDigestV3.compute(changedPhysical)
            .bindingManifestDigest()).isNotEqualTo(
                firstDigests.bindingManifestDigest()
            );
        assertThat(BimArtifactDigestV3.compute(changedPhysical)
            .artifactSetDigest()).isNotEqualTo(
                firstDigests.artifactSetDigest()
            );
    }

    @Test
    void schemasCannotBorrowEachOthersDigestPolicy() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimArtifactDigestV2.compute(
                v3Manifest("storage-object-99", "physical-version-1")
            ))
            .withMessageContaining("/2");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimArtifactDigestV3.compute(v2Manifest()))
            .withMessageContaining("/3");
    }

    private static BimArtifactManifestV2 v2Manifest() {
        return signed(
            BimArtifactManifestV2.SCHEMA_VERSION,
            new BimArtifactManifestV2.Source(
                "source-version-42",
                sha('a'),
                4096L
            ),
            false
        );
    }

    private static BimArtifactManifestV2 v3Manifest(
        String storageObjectId,
        String physicalObjectVersionId
    ) {
        return signed(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            new BimArtifactManifestV2.Source(
                "source-version-42",
                storageObjectId,
                physicalObjectVersionId,
                sha('a'),
                4096L
            ),
            true
        );
    }

    private static BimArtifactManifestV2 signed(
        String schemaVersion,
        BimArtifactManifestV2.Source source,
        boolean exact
    ) {
        List<BimArtifactManifestV2.Payload> payloads =
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> new BimArtifactManifestV2.Payload(
                    slot,
                    "bimart_" + sha((char) ('0' + slot.ordinal())),
                    sha((char) ('1' + slot.ordinal())),
                    128L + slot.ordinal(),
                    slot.defaultMimeType(),
                    true
                ))
                .toList();
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            schemaVersion,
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
            sha('b'),
            payloads,
            sha('0'),
            sha('0'),
            sha('0')
        );
        if (exact) {
            BimArtifactDigestV3.Digests digests =
                BimArtifactDigestV3.compute(unsigned);
            return new BimArtifactManifestV2(
                schemaVersion,
                unsigned.binding(),
                unsigned.source(),
                unsigned.converter(),
                unsigned.configHash(),
                unsigned.payloads(),
                digests.payloadSetDigest(),
                digests.bindingManifestDigest(),
                digests.artifactSetDigest()
            );
        }
        BimArtifactDigestV2.Digests digests =
            BimArtifactDigestV2.compute(unsigned);
        return new BimArtifactManifestV2(
            schemaVersion,
            unsigned.binding(),
            unsigned.source(),
            unsigned.converter(),
            unsigned.configHash(),
            unsigned.payloads(),
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    private static String sha(char value) {
        return String.valueOf(value).repeat(64);
    }
}
