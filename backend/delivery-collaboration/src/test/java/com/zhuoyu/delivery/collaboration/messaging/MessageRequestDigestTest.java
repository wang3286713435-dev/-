package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MessageRequestDigestTest {

    @Test
    void lengthPrefixedEncodingSeparatesBodyAndMentionBoundaries() {
        String embeddedSeparator = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            "a\u0000b",
            List.of("c")
        );
        String shiftedBoundary = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            "a",
            List.of("b", "c")
        );

        assertThat(embeddedSeparator).isNotEqualTo(shiftedBoundary);
    }
}
