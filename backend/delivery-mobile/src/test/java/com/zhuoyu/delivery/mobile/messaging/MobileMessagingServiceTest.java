package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationConversationType;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessageType;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingAccessGuard.ProjectAccess;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.ProjectSummary;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileMessagingServiceTest {

    private final MobileMessagingAccessGuard guard = mock(MobileMessagingAccessGuard.class);
    private final CollaborationMessagingService collaboration =
        mock(CollaborationMessagingService.class);
    private final MobileMessagingCursorCodec cursors = new MobileMessagingCursorCodec(
        "0123456789abcdef0123456789abcdef",
        "mobile-messaging-v1"
    );
    private final MobileMessagingService service = new MobileMessagingService(
        guard,
        collaboration,
        cursors
    );

    @Test
    void delegates_single_project_reads_to_the_existing_collaboration_service() {
        ProjectAccess access = access(503L, "项目 503", 88L, 7L);
        when(guard.require(current(503L), 503L, MobileMessagingAccessGuard.Action.VIEW))
            .thenReturn(access);
        var expected = new MessagingDtos.ConversationListResponse(
            503L,
            List.of(),
            null,
            "project-cursor",
            false
        );
        when(collaboration.listConversationsWithContext(
            503L,
            access.context(),
            null,
            null,
            30
        )).thenReturn(expected);

        assertThat(service.listConversations(current(503L), 503L, null, null, 30))
            .isSameAs(expected);
        verify(collaboration).listConversationsWithContext(
            503L,
            access.context(),
            null,
            null,
            30
        );
    }

    @Test
    void aggregates_and_stably_sorts_authorized_projects_on_the_server() {
        ProjectAccess p503 = access(503L, "项目 503", 88L, 7L);
        ProjectAccess p504 = access(504L, "项目 504", 89L, 3L);
        when(guard.listReadableProjects(current(503L))).thenReturn(List.of(p503, p504));
        when(collaboration.listConversationsWithContext(
            eq(503L), eq(p503.context()), any(), any(), eq(50)
        )).thenReturn(new MessagingDtos.ConversationListResponse(
            503L,
            List.of(conversation("conv_503", "2026-07-31T01:00:00Z")),
            null,
            "updates-503",
            false
        ));
        when(collaboration.listConversationsWithContext(
            eq(504L), eq(p504.context()), any(), any(), eq(50)
        )).thenReturn(new MessagingDtos.ConversationListResponse(
            504L,
            List.of(conversation("conv_504", "2026-07-31T02:00:00Z")),
            null,
            "updates-504",
            false
        ));

        var response = service.inbox(current(503L), null, null, 30);

        assertThat(response.items()).extracting(item -> item.project().projectId())
            .containsExactly("504", "503");
        assertThat(response.incrementalCursor()).isNotBlank();
        assertThat(response.incrementalCursor()).doesNotContain("updates-503");
    }

    @Test
    void returns_one_hundred_incremental_conversations_without_client_project_loops() {
        ProjectAccess p503 = access(503L, "项目 503", 88L, 7L);
        ProjectAccess p504 = access(504L, "项目 504", 89L, 3L);
        when(guard.listReadableProjects(current(503L))).thenReturn(List.of(p503, p504));
        List<MessagingDtos.ConversationSummary> first = conversations("503", 50);
        List<MessagingDtos.ConversationSummary> second = conversations("504", 50);
        when(collaboration.listConversationsWithContext(
            eq(503L), eq(p503.context()), any(), any(), eq(50)
        )).thenReturn(new MessagingDtos.ConversationListResponse(
            503L, first, null, "next-503", false
        ));
        when(collaboration.listConversationsWithContext(
            eq(504L), eq(p504.context()), any(), any(), eq(50)
        )).thenReturn(new MessagingDtos.ConversationListResponse(
            504L, second, null, "next-504", false
        ));
        var baseline = service.inbox(current(503L), null, null, 100);

        var response = service.inbox(
            current(503L),
            null,
            baseline.incrementalCursor(),
            100
        );

        assertThat(response.items()).hasSize(100);
        assertThat(response.hasMore()).isFalse();
    }

    @Test
    void aggregates_unread_and_mentions_per_project() {
        ProjectAccess p503 = access(503L, "项目 503", 88L, 7L);
        ProjectAccess p504 = access(504L, "项目 504", 89L, 3L);
        when(guard.listReadableProjects(current(503L))).thenReturn(List.of(p503, p504));
        when(collaboration.getUnreadSummaryWithContext(503L, p503.context()))
            .thenReturn(new MessagingDtos.UnreadSummaryResponse(503L, 4, 1));
        when(collaboration.getUnreadSummaryWithContext(504L, p504.context()))
            .thenReturn(new MessagingDtos.UnreadSummaryResponse(504L, 7, 2));

        var response = service.unreadSummary(current(503L));

        assertThat(response.unreadCount()).isEqualTo(11);
        assertThat(response.mentionCount()).isEqualTo(3);
        assertThat(response.projects()).hasSize(2);
    }

    private static List<MessagingDtos.ConversationSummary> conversations(
        String prefix,
        int count
    ) {
        List<MessagingDtos.ConversationSummary> values = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            values.add(conversation(
                "conv_" + prefix + "_" + index,
                "2026-07-31T02:" + String.format("%02d", index % 60) + ":00Z"
            ));
        }
        return values;
    }

    private static MessagingDtos.ConversationSummary conversation(
        String id,
        String createdAt
    ) {
        var sender = new MessagingDtos.MemberSummary("mbr_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "员工");
        var message = new MessagingDtos.Message(
            "msg_" + id,
            id,
            sender,
            CollaborationMessageType.TEXT,
            "消息",
            "1",
            List.of(),
            Instant.parse(createdAt)
        );
        return new MessagingDtos.ConversationSummary(
            id,
            CollaborationConversationType.DIRECT,
            "对话",
            sender,
            message,
            1,
            0,
            "1"
        );
    }

    private static ProjectAccess access(
        Long projectId,
        String projectName,
        Long memberId,
        long memberAuthVersion
    ) {
        return new ProjectAccess(
            new ProjectSummary(Long.toString(projectId), "P" + projectId, projectName),
            new WorkspaceAccessContext(
                null,
                42L,
                projectId,
                memberId,
                ProjectMembership.MemberType.INTERNAL,
                memberAuthVersion,
                null
            )
        );
    }

    private static CurrentMobileSession current(Long projectId) {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", projectId, 3L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
    }
}
