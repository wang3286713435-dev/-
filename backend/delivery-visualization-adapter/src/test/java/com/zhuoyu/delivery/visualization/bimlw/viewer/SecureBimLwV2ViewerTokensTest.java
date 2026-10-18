package com.zhuoyu.delivery.visualization.bimlw.viewer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SecureBimLwV2ViewerTokensTest {

    private final SecureBimLwV2ViewerTokens tokens =
        new SecureBimLwV2ViewerTokens();

    @Test
    void componentCursorIsOpaqueAndBoundToSessionArtifactAndQuery() {
        String cursor = tokens.newComponentCursor(
            101L,
            "a".repeat(64),
            "b".repeat(64),
            "c".repeat(64)
        );

        assertThat(cursor).startsWith("bimcompcur_");
        assertThat(tokens.componentCursorPosition(
            cursor,
            "a".repeat(64),
            "b".repeat(64),
            "c".repeat(64)
        )).isEqualTo(101L);
        assertThatThrownBy(() -> tokens.componentCursorPosition(
            cursor,
            "a".repeat(64),
            "d".repeat(64),
            "c".repeat(64)
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
