package com.zhuoyu.delivery.visualization.bimlw.viewer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimLwV2ViewerRangeTest {

    @Test
    void resolvesOneHttpRangeWithoutLoadingTheWholeArtifact() {
        assertThat(BimLwV2ViewerRange.resolve("bytes=1024-2047", 10_000L))
            .contains(new BimLwV2ViewerRange.Resolved(1024L, 1024L));
    }

    @Test
    void resolvesSuffixRangeAgainstTheExactArtifactSize() {
        assertThat(BimLwV2ViewerRange.resolve("bytes=-512", 10_000L))
            .contains(new BimLwV2ViewerRange.Resolved(9_488L, 512L));
    }
}
