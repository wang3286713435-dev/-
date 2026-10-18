package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.Test;

class BimArtifactDigestV2ContractTest {

    @Test
    void computesStableDomainSeparatedDigestsAndVerifiesTheManifest() {
        BimArtifactManifestV2 unsigned = manifest(sha('c'), sha('d'), sha('e'));

        BimArtifactDigestV2.Digests digests = BimArtifactDigestV2.compute(unsigned);
        BimArtifactManifestV2 signed = manifest(
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );

        assertThat(digests.payloadSetDigest())
            .isEqualTo("b36c25b03f8fbba27405aee9a4181206ac6b7281cd937e808d02b73120bce7b0");
        assertThat(digests.bindingManifestDigest())
            .isEqualTo("505cf8a2e7363c879dac527ca4e9b7e76d8a886e090f7fbaebeeb03a04bf8c2c");
        assertThat(digests.artifactSetDigest())
            .isEqualTo("dc834efe5d9c422077e2039c8b0dcc1813470141bdce34c5601ca8c27c480558");
        assertThat(BimArtifactDigestV2.verify(signed)).isEqualTo(digests);
    }

    @Test
    void payloadDigestIsReusableButBindingDigestBindsOpaqueArtifactRefs() {
        BimArtifactManifestV2 first = manifest(sha('c'), sha('d'), sha('e'));
        List<BimArtifactManifestV2.Payload> reboundPayloads = first.payloads()
            .stream()
            .map(payload -> new BimArtifactManifestV2.Payload(
                payload.slot(),
                "bimart_" + sha((char) ('8' - payload.slot().ordinal())),
                payload.checksum(),
                payload.sizeBytes(),
                payload.mimeType(),
                payload.bindingNeutral()
            ))
            .toList();
        BimArtifactManifestV2 rebound = manifest(
            reboundPayloads,
            sha('c'),
            sha('d'),
            sha('e')
        );

        assertThat(BimArtifactDigestV2.compute(rebound).payloadSetDigest())
            .isEqualTo(BimArtifactDigestV2.compute(first).payloadSetDigest());
        assertThat(BimArtifactDigestV2.compute(rebound).bindingManifestDigest())
            .isNotEqualTo(BimArtifactDigestV2.compute(first).bindingManifestDigest());
    }

    @Test
    void rejectsAnyClaimedAggregateDigestThatDoesNotMatchCanonicalBytes() {
        BimArtifactDigestV2.Digests expected = BimArtifactDigestV2.compute(
            manifest(sha('c'), sha('d'), sha('e'))
        );
        BimArtifactManifestV2 tampered = manifest(
            sha('f'),
            expected.bindingManifestDigest(),
            expected.artifactSetDigest()
        );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimArtifactDigestV2.verify(tampered))
            .withMessageContaining("payloadSetDigest");
    }

    @Test
    void rejectsSizesThatCannotRoundTripThroughTheTypeScriptContract() {
        BimArtifactManifestV2 base = manifest(sha('c'), sha('d'), sha('e'));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimArtifactManifestV2(
                base.manifestSchemaVersion(),
                base.binding(),
                new BimArtifactManifestV2.Source(
                    "source-version-42",
                    sha('a'),
                    9_007_199_254_740_992L
                ),
                base.converter(),
                base.configHash(),
                base.payloads(),
                base.payloadSetDigest(),
                base.bindingManifestDigest(),
                base.artifactSetDigest()
            ))
            .withMessageContaining("safe integer");

        BimArtifactManifestV2.Payload first = base.payloads().getFirst();
        List<BimArtifactManifestV2.Payload> oversized = base.payloads()
            .stream()
            .map(payload -> payload == first
                ? new BimArtifactManifestV2.Payload(
                    first.slot(),
                    first.artifactRef(),
                    first.checksum(),
                    9_007_199_254_740_992L,
                    first.mimeType(),
                    true
                )
                : payload)
            .toList();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> manifest(
                oversized,
                base.payloadSetDigest(),
                base.bindingManifestDigest(),
                base.artifactSetDigest()
            ))
            .withMessageContaining("safe integer");
    }

    @Test
    void rejectsDisplayNamesWhitespaceAndMalformedUnicodeFromOpaqueIds() {
        BimArtifactManifestV2 base = manifest(sha('c'), sha('d'), sha('e'));
        for (String invalid : List.of(
            "项目-五零三",
            "\u00a0project-503\u00a0",
            "project/503",
            "broken-\ud800"
        )) {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> new BimArtifactManifestV2.Binding(
                    invalid,
                    base.binding().modelId(),
                    base.binding().canonicalAssetUuid(),
                    base.binding().fileId(),
                    base.binding().revisionId()
                ))
                .withMessageContaining("opaque ASCII identifier");
        }
        assertThat(new BimArtifactManifestV2.Binding(
            "a".repeat(256),
            base.binding().modelId(),
            base.binding().canonicalAssetUuid(),
            base.binding().fileId(),
            base.binding().revisionId()
        ).projectId()).hasSize(256);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimArtifactManifestV2.Binding(
                "a".repeat(257),
                base.binding().modelId(),
                base.binding().canonicalAssetUuid(),
                base.binding().fileId(),
                base.binding().revisionId()
            ));
    }

    private static BimArtifactManifestV2 manifest(
        String payloadSetDigest,
        String bindingManifestDigest,
        String artifactSetDigest
    ) {
        return manifest(
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> new BimArtifactManifestV2.Payload(
                    slot,
                    "bimart_" + sha((char) ('0' + slot.ordinal())),
                    sha((char) ('1' + slot.ordinal())),
                    128L + slot.ordinal(),
                    slot.defaultMimeType(),
                    true
                ))
                .toList(),
            payloadSetDigest,
            bindingManifestDigest,
            artifactSetDigest
        );
    }

    private static BimArtifactManifestV2 manifest(
        List<BimArtifactManifestV2.Payload> payloads,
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
            new BimArtifactManifestV2.Source(
                "source-version-42",
                sha('a'),
                4096L
            ),
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS",
                "3.4.7",
                "worker-build-0123456789abcdef"
            ),
            sha('b'),
            payloads,
            payloadSetDigest,
            bindingManifestDigest,
            artifactSetDigest
        );
    }

    private static String sha(char value) {
        return String.valueOf(value).repeat(64);
    }
}
