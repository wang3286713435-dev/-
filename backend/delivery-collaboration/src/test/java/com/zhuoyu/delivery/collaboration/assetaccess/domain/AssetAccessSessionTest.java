package com.zhuoyu.delivery.collaboration.assetaccess.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AssetAccessSessionTest {

    @Test
    void revisionAndLegacyTargetsAreMutuallyExclusiveByType() {
        var revision = new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "sha256:ABC");
        var legacy = new AssetAccessSession.LegacyTarget(503L, 89L, 22L, "def");

        assertThat(revision.checksum()).isEqualTo("abc");
        assertThat(legacy.checksum()).isEqualTo("def");
    }

    @Test
    void incompleteOrBlankFixedTargetsAreRejected() {
        assertThatThrownBy(() -> new AssetAccessSession.RevisionTarget(503L, 88L, null, "abc"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssetAccessSession.LegacyTarget(503L, 88L, 22L, " "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssetAccessSession.LegacyTarget(503L, 88L, 22L, "sha256:"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssetAccessSession.New(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest("digest"),
            101L,
            7L,
            503L,
            81L,
            0L,
            AssetAccessSession.Action.PREVIEW,
            AssetAccessSession.SelectionMode.FIXED_REVISION,
            null,
            0L,
            new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "abc"),
            java.time.Instant.parse("2026-07-22T01:00:00Z")
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void selectionModeRequiresTheMatchingEpochShape() {
        var target = new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "abc");
        var current = new AssetAccessSession.New(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest("digest"),
            101L,
            7L,
            503L,
            81L,
            4L,
            AssetAccessSession.Action.PREVIEW,
            AssetAccessSession.SelectionMode.CURRENT,
            0L,
            0L,
            target,
            java.time.Instant.parse("2026-07-22T01:00:00Z")
        );

        assertThat(current.selectionMode()).isEqualTo(AssetAccessSession.SelectionMode.CURRENT);
        assertThat(current.currentRevisionEpoch()).isZero();
        assertThat(current.lifecycleEpoch()).isZero();
        assertThatThrownBy(() -> new AssetAccessSession.New(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest("digest-fixed"),
            101L,
            7L,
            503L,
            81L,
            4L,
            AssetAccessSession.Action.PREVIEW,
            AssetAccessSession.SelectionMode.FIXED_REVISION,
            1L,
            0L,
            target,
            java.time.Instant.parse("2026-07-22T01:00:00Z")
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
