package com.zhuoyu.delivery.collaboration.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProjectAuditQueryServiceTest {

    @Test
    void checksLiveAuditPermissionAndReturnsOnlySafeOpaqueProjection() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        var context = new WorkspaceAccessContext(
            101L,
            7L,
            503L,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-28T10:10:00Z")
        );
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context);
        when(repository.listBefore(503L, Long.MAX_VALUE, 3)).thenReturn(List.of(
            row(93L, 503L, 7L, "SENT", "2026-07-28T10:03:00Z"),
            row(92L, 503L, null, "RECORDED", "2026-07-28T10:02:00Z"),
            row(91L, 503L, 8L, "REJECTED", "2026-07-28T10:01:00Z")
        ));
        var service = new ProjectAuditQueryService(
            workspaceAccess,
            authorization,
            repository,
            new ProjectAuditCursorCodec(
                "candidate-audit-cursor-secret-at-least-32-bytes",
                "v1"
            )
        );

        var page = service.list(503L, "workspace-token", null, 2);

        verify(workspaceAccess).requireProjectAccess(503L, "workspace-token");
        verify(authorization).requireAllowed(
            7L,
            503L,
            "COLLAB_AUDIT:VIEW:PROJECT",
            "PROJECT"
        );
        assertThat(page.projectId()).isEqualTo(503L);
        assertThat(page.items()).hasSize(2);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).startsWith("aud_");
        assertThat(page.items().getFirst())
            .extracting(
                ProjectAuditDtos.AuditEvent::traceId,
                ProjectAuditDtos.AuditEvent::action,
                ProjectAuditDtos.AuditEvent::result,
                ProjectAuditDtos.AuditEvent::occurredAt
            )
            .containsExactly(
                String.format("%032x", 93L),
                "collaboration.message.send",
                "SENT",
                Instant.parse("2026-07-28T10:03:00Z")
            );
        assertThat(page.items().getFirst().actor()).startsWith("act_");
        assertThat(page.items().getFirst().target().id()).startsWith("tgt_");
        assertThat(page.items().get(1).actor()).isEqualTo("SYSTEM");
    }

    @Test
    void suppressesLegacyTraceAndNeverReturnsRawSensitiveDetailsOrTarget() throws Exception {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        var context = new WorkspaceAccessContext(
            101L,
            7L,
            503L,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-28T10:10:00Z")
        );
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context);
        when(repository.listBefore(503L, Long.MAX_VALUE, 2)).thenReturn(List.of(
            new ProjectAuditRepository.ProjectAuditRow(
                93L,
                503L,
                7L,
                "password=sample-sensitive-password",
                "NAS_BUCKET/objectKey",
                "nas://server/private-bucket/raw-object-key",
                "legacy trace with user supplied text",
                "{\"after\":{\"result\":\"SENT\",\"body\":\"secret message\","+
                    "\"password\":\"sample-sensitive-password\",\"token\":\"private-token\","+
                    "\"bucket\":\"private-bucket\",\"objectKey\":\"raw-object-key\"}}",
                Instant.parse("2026-07-28T10:03:00Z")
            )
        ));
        var service = new ProjectAuditQueryService(
            workspaceAccess,
            authorization,
            repository,
            new ProjectAuditCursorCodec(
                "candidate-audit-cursor-secret-at-least-32-bytes",
                "v1"
            )
        );

        var page = service.list(503L, "workspace-token", null, 1);
        String responseJson = new ObjectMapper()
            .findAndRegisterModules()
            .writeValueAsString(page);

        assertThat(page.items().getFirst().traceId()).isNull();
        assertThat(page.items().getFirst().action()).isEqualTo("collaboration.unknown");
        assertThat(page.items().getFirst().target().type()).isEqualTo("UNKNOWN");
        assertThat(page.items().getFirst().result()).isEqualTo("SENT");
        assertThat(responseJson)
            .doesNotContain(
                "secret message",
                "sample-sensitive-password",
                "private-token",
                "private-bucket",
                "raw-object-key",
                "nas://",
                "password",
                "objectKey"
            );
    }

    @Test
    void deniesMissingAuditPermissionBeforeReadingAnyAuditRow() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        var context = context(503L, ProjectMembership.MemberType.INTERNAL);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context);
        org.mockito.Mockito.doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            7L,
            503L,
            "COLLAB_AUDIT:VIEW:PROJECT",
            "PROJECT"
        );
        var service = service(workspaceAccess, authorization, repository);

        assertThatThrownBy(() -> service.list(503L, "workspace-token", null, 20))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
            );

        verify(repository, never()).listBefore(anyLong(), anyLong(), anyInt());
    }

    @Test
    void failsClosedIfTheRepositoryEverReturnsAnotherProjectsRow() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context(503L, ProjectMembership.MemberType.INTERNAL));
        when(repository.listBefore(503L, Long.MAX_VALUE, 21)).thenReturn(List.of(
            row(93L, 504L, 7L, "SENT", "2026-07-28T10:03:00Z")
        ));
        var service = service(workspaceAccess, authorization, repository);

        assertThatThrownBy(() -> service.list(503L, "workspace-token", null, 20))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_RESOURCE_NOT_FOUND")
            );
    }

    @Test
    void rejectsAnExternalMemberBeforePermissionOrLedgerLookup() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context(503L, ProjectMembership.MemberType.EXTERNAL));
        var service = service(workspaceAccess, authorization, repository);

        assertThatThrownBy(() -> service.list(503L, "workspace-token", null, 20))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
            );

        verify(authorization, never()).requireAllowed(
            anyLong(), anyLong(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString()
        );
        verify(repository, never()).listBefore(anyLong(), anyLong(), anyInt());
    }

    private static WorkspaceAccessContext context(
        Long projectId,
        ProjectMembership.MemberType memberType
    ) {
        return new WorkspaceAccessContext(
            101L,
            7L,
            projectId,
            81L,
            memberType,
            4L,
            Instant.parse("2026-07-28T10:10:00Z")
        );
    }

    private static ProjectAuditQueryService service(
        WorkspaceAccessService workspaceAccess,
        ProjectAuthorizationApplicationService authorization,
        ProjectAuditRepository repository
    ) {
        return new ProjectAuditQueryService(
            workspaceAccess,
            authorization,
            repository,
            new ProjectAuditCursorCodec(
                "candidate-audit-cursor-secret-at-least-32-bytes",
                "v1"
            )
        );
    }

    private static ProjectAuditRepository.ProjectAuditRow row(
        long id,
        Long projectId,
        Long actorUserId,
        String result,
        String occurredAt
    ) {
        return new ProjectAuditRepository.ProjectAuditRow(
            id,
            projectId,
            actorUserId,
            "collaboration.message.send",
            "COLLABORATION_MESSAGE",
            "msg_0123456789abcdef0123456789abcdef",
            String.format("%032x", id),
            "{\"after\":{\"result\":\"" + result + "\",\"body\":\"must-not-leak\"}}",
            Instant.parse(occurredAt)
        );
    }
}
