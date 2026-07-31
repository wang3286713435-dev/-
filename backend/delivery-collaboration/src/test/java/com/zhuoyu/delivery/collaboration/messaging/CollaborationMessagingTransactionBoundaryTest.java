package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

class CollaborationMessagingTransactionBoundaryTest {

    @Test
    void accessOrchestrationRunsBeforeAnyReadOrWriteTransaction() throws Exception {
        assertNotTransactional("listConversations", Long.class, String.class, String.class,
            String.class, int.class);
        assertNotTransactional("listMessages", Long.class, String.class, String.class,
            String.class, String.class, int.class);
        assertNotTransactional("listMentions", Long.class, String.class, String.class,
            String.class, int.class);
        assertNotTransactional("listMentionCandidates", Long.class, String.class,
            String.class, int.class);
        assertNotTransactional("openDirectConversation", Long.class, String.class,
            MessagingDtos.DirectConversationRequest.class);
        assertNotTransactional("updateReadPosition", Long.class, String.class, String.class,
            MessagingDtos.ReadPositionRequest.class);

        Class<?> writer = Class.forName(
            "com.zhuoyu.delivery.collaboration.messaging.CollaborationConversationWriteService"
        );
        Transactional openDirect = writer.getMethod(
            "openDirect",
            Class.forName(
                "com.zhuoyu.delivery.collaboration.messaging.CollaborationConversationWriteService$OpenDirectCommand"
            )
        ).getAnnotation(Transactional.class);
        Transactional advanceRead = writer.getMethod(
            "advanceReadPosition",
            Class.forName(
                "com.zhuoyu.delivery.collaboration.messaging.CollaborationConversationWriteService$AdvanceReadCommand"
            )
        ).getAnnotation(Transactional.class);

        assertThat(openDirect).isNotNull();
        assertThat(openDirect.isolation()).isEqualTo(Isolation.READ_COMMITTED);
        assertThat(advanceRead).isNotNull();
        assertThat(advanceRead.isolation()).isEqualTo(Isolation.READ_COMMITTED);

        Transactional sendMessage = CollaborationMessageWriteService.class.getMethod(
            "execute",
            CollaborationMessageWriteService.Command.class
        ).getAnnotation(Transactional.class);
        assertThat(sendMessage).isNotNull();
        assertThat(sendMessage.isolation()).isEqualTo(Isolation.READ_COMMITTED);

        assertThat(CollaborationConversationWriteService.class.getConstructors())
            .singleElement()
            .satisfies(constructor -> assertThat(constructor.getParameterTypes())
                .contains(ProjectSpaceRepository.class, CoreProjectMembershipSource.class));
        assertThat(CollaborationMessageWriteService.class.getConstructors())
            .singleElement()
            .satisfies(constructor -> assertThat(constructor.getParameterTypes())
                .contains(ProjectSpaceRepository.class, CoreProjectMembershipSource.class));
    }

    private static void assertNotTransactional(String name, Class<?>... parameterTypes)
        throws Exception {
        assertThat(CollaborationMessagingService.class
            .getMethod(name, parameterTypes)
            .getAnnotation(Transactional.class))
            .isNull();
    }
}
