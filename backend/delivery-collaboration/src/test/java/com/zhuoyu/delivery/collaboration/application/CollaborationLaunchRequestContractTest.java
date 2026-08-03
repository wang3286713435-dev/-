package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CollaborationLaunchRequestContractTest {

    @Test
    void carriesOpaqueConversationIdWithoutBreakingExistingTargets() {
        var messages = new CollaborationDtos.LaunchRequest(
            "MESSAGES",
            null,
            "cnv_0123456789abcdef0123456789abcdef"
        );
        var home = new CollaborationDtos.LaunchRequest("HOME", null);

        assertThat(messages.conversationId())
            .isEqualTo("cnv_0123456789abcdef0123456789abcdef");
        assertThat(home.conversationId()).isNull();
    }
}
