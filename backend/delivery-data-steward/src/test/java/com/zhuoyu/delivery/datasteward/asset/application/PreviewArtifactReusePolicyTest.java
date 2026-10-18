package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PreviewArtifactReusePolicyTest {

    @Test
    void reusesOnlyTheCompletedArtifactBoundToTheExactActiveObjectVersion() {
        assertThat(PreviewArtifactReusePolicy.canReuse(
            41L, 41L, "AVAILABLE", "OBJECT_STORED", "COMPLETED", "sha-41", "sha-41"
        )).isTrue();

        assertThat(PreviewArtifactReusePolicy.canReuse(
            40L, 41L, "AVAILABLE", "OBJECT_STORED", "COMPLETED", "sha-41", "sha-41"
        )).isFalse();
        assertThat(PreviewArtifactReusePolicy.canReuse(
            41L, 41L, "AVAILABLE", "OBJECT_STORED", "COMPLETED", "sha-old", "sha-41"
        )).isFalse();
        assertThat(PreviewArtifactReusePolicy.canReuse(
            41L, 41L, "NOT_STARTED", "PENDING", "NOT_STARTED", "sha-41", "sha-41"
        )).isFalse();
    }
}
