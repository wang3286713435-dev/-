package com.zhuoyu.delivery.collaboration.session.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ViewerSessionTest {

    @Test
    void revisionIdentifierAndChecksumMustBePresentTogether() {
        assertThatThrownBy(() -> session(12L, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> session(null, "abc"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> session(12L, " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void newViewerSessionEnforcesTheSameRevisionBindingInvariant() {
        assertThatThrownBy(() -> new ViewerSession.New(
            new TokenDigest("handle"),
            new TokenDigest("cookie"),
            101L,
            7L,
            503L,
            81L,
            3L,
            99L,
            12L,
            null,
            "root.glt",
            Instant.parse("2026-07-22T01:05:00Z")
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private static ViewerSession session(Long revisionId, String revisionChecksum) {
        return new ViewerSession(
            1L,
            101L,
            7L,
            503L,
            81L,
            3L,
            99L,
            revisionId,
            revisionChecksum,
            "root.glt",
            new TokenDigest("cookie"),
            Instant.parse("2026-07-22T01:05:00Z")
        );
    }
}
