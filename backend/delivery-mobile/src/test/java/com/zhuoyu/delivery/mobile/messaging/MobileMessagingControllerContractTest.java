package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

class MobileMessagingControllerContractTest {

    @Test
    void exposes_only_the_frozen_mobile_routes() {
        assertMapping("listMobileMessagingInbox", GetMapping.class, MobileMessagingRoutes.INBOX);
        assertMapping(
            "getMobileMessagingUnreadSummary",
            GetMapping.class,
            MobileMessagingRoutes.UNREAD_SUMMARY
        );
        assertMapping(
            "listMobileMessagingMentions",
            GetMapping.class,
            MobileMessagingRoutes.MENTIONS
        );
        assertMapping(
            "getMobileMessagingNotificationPreference",
            GetMapping.class,
            MobileMessagingRoutes.NOTIFICATION_PREFERENCE
        );
        assertMapping(
            "updateMobileMessagingNotificationPreference",
            PutMapping.class,
            MobileMessagingRoutes.NOTIFICATION_PREFERENCE
        );
        assertMapping(
            "listMobileProjectConversations",
            GetMapping.class,
            MobileMessagingRoutes.PROJECT_CONVERSATIONS
        );
        assertMapping(
            "openMobileDirectConversation",
            PostMapping.class,
            MobileMessagingRoutes.PROJECT_DIRECT_CONVERSATIONS
        );
        assertMapping(
            "listMobileConversationMessages",
            GetMapping.class,
            MobileMessagingRoutes.PROJECT_MESSAGES
        );
        assertMapping(
            "sendMobileConversationMessage",
            PostMapping.class,
            MobileMessagingRoutes.PROJECT_MESSAGES
        );
        assertMapping(
            "updateMobileConversationReadPosition",
            PutMapping.class,
            MobileMessagingRoutes.PROJECT_READ_POSITION
        );
        assertMapping(
            "listMobileMentionCandidates",
            GetMapping.class,
            MobileMessagingRoutes.PROJECT_MENTION_CANDIDATES
        );
    }

    private static void assertMapping(
        String methodName,
        Class<? extends java.lang.annotation.Annotation> annotationType,
        String expectedPath
    ) {
        Method method = Arrays.stream(MobileMessagingController.class.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(methodName))
            .findFirst()
            .orElseThrow();
        java.lang.annotation.Annotation annotation = method.getAnnotation(annotationType);
        String[] paths = switch (annotation) {
            case GetMapping mapping -> mapping.value();
            case PostMapping mapping -> mapping.value();
            case PutMapping mapping -> mapping.value();
            default -> throw new AssertionError("Unsupported mapping");
        };
        assertThat(paths).containsExactly(expectedPath);
    }
}
