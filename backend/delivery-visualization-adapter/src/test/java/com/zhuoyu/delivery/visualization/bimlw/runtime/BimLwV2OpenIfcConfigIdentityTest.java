package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2OpenIfcConfigIdentityTest {

    private static final String IFC_IMAGE_DIGEST =
        "sha256:" + "a".repeat(64);

    @Test
    void changesWhenTheIfcOciImageDigestChanges() {
        String baseline = BimLwV2OpenIfcConfigIdentity.configHash(
            "0.8.3",
            "git-" + "b".repeat(40),
            IFC_IMAGE_DIGEST
        );

        assertThat(
            BimLwV2OpenIfcConfigIdentity.configHash(
                "0.8.3",
                "git-" + "b".repeat(40),
                "sha256:" + "c".repeat(64)
            )
        ).isNotEqualTo(baseline);
    }

    @Test
    void matchesTheCrossLanguageGoldenConfigDigest() {
        assertThat(
            BimLwV2OpenIfcConfigIdentity.configHash(
                "0.8.3",
                "git-" + "b".repeat(40),
                IFC_IMAGE_DIGEST
            )
        ).isEqualTo(
            "ff142ea63603029d15f0c5bfa749b26d42e25b75cfab13a23b68632eb8014d14"
        );
    }

    @Test
    void changesWhenTheAnalysisAlgorithmIdentityChanges() {
        String baseline = BimLwV2OpenIfcConfigIdentity.configHash(
            "0.8.3",
            "git-" + "b".repeat(40),
            IFC_IMAGE_DIGEST
        );

        assertThat(
            BimLwV2OpenIfcConfigIdentity.configHash(
                "0.8.4",
                "git-" + "b".repeat(40),
                IFC_IMAGE_DIGEST
            )
        ).isNotEqualTo(baseline);
        assertThat(
            BimLwV2OpenIfcConfigIdentity.configHash(
                "0.8.3",
                "git-" + "c".repeat(40),
                IFC_IMAGE_DIGEST
            )
        ).isNotEqualTo(baseline);
    }

    @Test
    void rejectsUnversionedOrMutableAnalysisIdentity() {
        assertThatThrownBy(() ->
            BimLwV2OpenIfcConfigIdentity.configHash(
                "../latest",
                "git-" + "b".repeat(40),
                IFC_IMAGE_DIGEST
            )
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            BimLwV2OpenIfcConfigIdentity.configHash(
                "0.8.3",
                "git-latest",
                IFC_IMAGE_DIGEST
            )
        ).isInstanceOf(IllegalArgumentException.class);
    }
}
