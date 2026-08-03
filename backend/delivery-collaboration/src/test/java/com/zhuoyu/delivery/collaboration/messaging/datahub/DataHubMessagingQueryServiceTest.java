package com.zhuoyu.delivery.collaboration.messaging.datahub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationConversationType;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessageType;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingAccessGuard.ProjectAccess;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingAccessGuard.ReadableProjects;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.ProjectSummary;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DataHubMessagingQueryServiceTest {

    private final DataHubMessagingAccessGuard access = mock(DataHubMessagingAccessGuard.class);
    private final CollaborationMessagingService collaboration =
        mock(CollaborationMessagingService.class);
    private final DataHubMessagingCursorCodec cursors = new DataHubMessagingCursorCodec(
        "0123456789abcdef0123456789abcdef",
        "datahub-messaging-v1"
    );
    private final DataHubMessagingQueryService service = new DataHubMessagingQueryService(
        access,
        collaboration,
        cursors
    );

    @Test
    void aggregates_authorized_projects_and_sorts_the_latest_conversations_server_side() {
        ProjectAccess p503 = access(503L, 88L, 7L);
        ProjectAccess p504 = access(504L, 89L, 3L);
        when(access.currentReadableProjects()).thenReturn(new ReadableProjects(
            new AuthenticatedPrincipal(42L, "employee", 503L, 3L),
            List.of(p503, p504)
        ));
        when(collaboration.listConversationsWithContext(
            eq(503L), eq(p503.context()), any(), eq(null), eq(50)
        )).thenReturn(conversations(503L, "cnv_503", "2026-08-03T01:00:00Z"));
        when(collaboration.listConversationsWithContext(
            eq(504L), eq(p504.context()), any(), eq(null), eq(50)
        )).thenReturn(conversations(504L, "cnv_504", "2026-08-03T02:00:00Z"));

        var result = service.inbox(null, 20);

        assertThat(result.items())
            .extracting(item -> item.project().projectId())
            .containsExactly(504L, 503L);
        assertThat(result.hasMore()).isFalse();
        assertThat(result.nextCursor()).isNull();
    }

    @Test
    void stops_reading_each_project_once_the_global_page_can_be_filled() {
        ProjectAccess p503 = access(503L, 88L, 7L);
        when(access.currentReadableProjects()).thenReturn(new ReadableProjects(
            new AuthenticatedPrincipal(42L, "employee", 503L, 3L),
            List.of(p503)
        ));
        when(collaboration.listConversationsWithContext(
            eq(503L), eq(p503.context()), eq(null), eq(null), eq(50)
        )).thenReturn(conversations(503L, 3, true));

        var result = service.inbox(null, 2);

        assertThat(result.items()).hasSize(2);
        assertThat(result.hasMore()).isTrue();
        verify(collaboration, times(1)).listConversationsWithContext(
            eq(503L), eq(p503.context()), eq(null), eq(null), eq(50)
        );
    }

    private static MessagingDtos.ConversationListResponse conversations(
        Long projectId,
        String conversationId,
        String timestamp
    ) {
        var sender = new MessagingDtos.MemberSummary(
            "mbr_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "员工"
        );
        var message = new MessagingDtos.Message(
            "msg_" + conversationId,
            conversationId,
            sender,
            CollaborationMessageType.TEXT,
            "消息摘要",
            "1",
            List.of(),
            Instant.parse(timestamp)
        );
        var conversation = new MessagingDtos.ConversationSummary(
            conversationId,
            CollaborationConversationType.DIRECT,
            "对话",
            sender,
            message,
            1,
            0,
            "1"
        );
        return new MessagingDtos.ConversationListResponse(
            projectId,
            List.of(conversation),
            null,
            "updates-" + projectId,
            false
        );
    }

    private static MessagingDtos.ConversationListResponse conversations(
        Long projectId,
        int count,
        boolean hasMore
    ) {
        List<MessagingDtos.ConversationSummary> items = IntStream.range(0, count)
            .mapToObj(index -> conversations(
                projectId,
                "cnv_" + String.format("%032x", index + 1),
                "2026-08-03T0" + (index + 1) + ":00:00Z"
            ).items().getFirst())
            .toList();
        return new MessagingDtos.ConversationListResponse(
            projectId,
            items,
            hasMore ? "older-project-page" : null,
            "updates-" + projectId,
            hasMore
        );
    }

    private static ProjectAccess access(Long projectId, Long memberId, long authVersion) {
        return new ProjectAccess(
            new ProjectSummary(projectId, "P" + projectId, "项目 " + projectId),
            new WorkspaceAccessContext(
                null,
                42L,
                projectId,
                memberId,
                ProjectMembership.MemberType.INTERNAL,
                authVersion,
                null
            )
        );
    }
}
