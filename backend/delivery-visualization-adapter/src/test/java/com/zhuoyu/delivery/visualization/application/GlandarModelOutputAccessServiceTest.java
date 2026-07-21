package com.zhuoyu.delivery.visualization.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class GlandarModelOutputAccessServiceTest {

    @Test
    void revisionAwareTicketRemainsBoundToItsExactRevisionAndObjectVersion() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        RevisionPreviewSourceService revisionSources = mock(RevisionPreviewSourceService.class);
        GlandarViewerSessionService sessions = new GlandarViewerSessionService(
            Clock.fixed(Instant.parse("2026-07-13T12:00:00Z"), ZoneOffset.UTC));
        LightweightJobRecord job = readyRevisionJob(31L, 21L, "ready-model", 701L, 41L);
        RevisionPreviewSource source = new RevisionPreviewSource(
            21L, 8L, 41L, 701L, 801L, "a".repeat(64), "application/octet-stream",
            1024L, Instant.parse("2026-07-13T11:00:00Z"));
        when(projectAccess.requireAccessibleProject(7L, 21L)).thenReturn(project(21L));
        when(revisionSources.requireFixed(21L, 8L, 41L, 701L)).thenReturn(source);
        when(jobs.findById(21L, 31L)).thenReturn(Optional.of(job));
        GlandarModelOutputAccessService service = new GlandarModelOutputAccessService(
            sessions, jobs, projectAccess, activeUsers(), revisionSources);

        var issued = service.issue(7L, job);
        var authorized = service.authorizeTicket(issued.ticket());

        assertThat(authorized.jobId()).isEqualTo(31L);
        verify(revisionSources, org.mockito.Mockito.times(2))
            .requireFixed(21L, 8L, 41L, 701L);
    }

    @Test
    void ticketRequestRevalidatesProjectAccessAndReadyJobBinding() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        GlandarViewerSessionService sessions = new GlandarViewerSessionService(
            Clock.fixed(Instant.parse("2026-07-13T12:00:00Z"), ZoneOffset.UTC)
        );
        var issued = sessions.issue(7L, 21L, 31L, "ready-model");
        when(projectAccess.requireAccessibleProject(7L, 21L)).thenReturn(project(21L));
        when(jobs.findById(21L, 31L)).thenReturn(Optional.of(readyJob(31L, 21L, "ready-model")));

        var access = new GlandarModelOutputAccessService(
            sessions, jobs, projectAccess, activeUsers(), revisionSources())
            .authorizeTicket(issued.ticket());

        assertThat(access)
            .extracting(
                GlandarModelOutputAccessService.AuthorizedModelOutput::userId,
                GlandarModelOutputAccessService.AuthorizedModelOutput::projectId,
                GlandarModelOutputAccessService.AuthorizedModelOutput::jobId,
                GlandarModelOutputAccessService.AuthorizedModelOutput::lightweightName
            )
            .containsExactly(7L, 21L, 31L, "ready-model");
        verify(projectAccess).requireAccessibleProject(7L, 21L);
    }

    @Test
    void removedProjectAccessInvalidatesAnAlreadyIssuedTicketImmediately() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        GlandarViewerSessionService sessions = new GlandarViewerSessionService(
            Clock.fixed(Instant.parse("2026-07-13T12:00:00Z"), ZoneOffset.UTC)
        );
        var issued = sessions.issue(7L, 21L, 31L, "ready-model");
        when(projectAccess.requireAccessibleProject(7L, 21L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND", "当前项目不存在或无权访问", HttpStatus.NOT_FOUND
        ));

        BusinessException exception = catchThrowableOfType(
            () -> new GlandarModelOutputAccessService(
                sessions, jobs, projectAccess, activeUsers(), revisionSources())
                .authorizeTicket(issued.ticket()),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("GLANDAR_MODEL_OUTPUT_FORBIDDEN");
        verify(jobs, never()).findById(21L, 31L);
    }

    @Test
    void legacyPathUsesAuthenticatedCurrentProjectAndMappedReadyJob() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        when(projectAccess.requireAccessibleProject(7L, 21L)).thenReturn(project(21L));
        when(jobs.findReadyByProjectAndLightweightName(21L, "ready-model"))
            .thenReturn(Optional.of(readyJob(31L, 21L, "ready-model")));

        var access = new GlandarModelOutputAccessService(
            new GlandarViewerSessionService(), jobs, projectAccess, activeUsers(), revisionSources()
        ).authorizeLegacy(new AuthenticatedPrincipal(7L, "member", 21L), "ready-model");

        assertThat(access.projectId()).isEqualTo(21L);
        assertThat(access.jobId()).isEqualTo(31L);
        verify(jobs).findReadyByProjectAndLightweightName(21L, "ready-model");
    }

    @Test
    void issuesControlledViewerUrlWithoutExposingTheModelDirectory() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        when(projectAccess.requireAccessibleProject(7L, 21L)).thenReturn(project(21L));
        GlandarModelOutputAccessService service = new GlandarModelOutputAccessService(
            new GlandarViewerSessionService(
                Clock.fixed(Instant.parse("2026-07-13T12:00:00Z"), ZoneOffset.UTC)
            ),
            jobs,
            projectAccess,
            activeUsers(),
            revisionSources()
        );

        var issued = service.issue(7L, readyJob(31L, 21L, "ready-model"));

        assertThat(issued.ticket()).matches("[A-Za-z0-9_-]{43}");
        assertThat(issued.modelAccessAddress())
            .isEqualTo("/api/visualization-adapter/viewer-assets/" + issued.ticket() + "/root.glt")
            .doesNotContain("ready-model");
        assertThat(issued.expiresAt()).isEqualTo(Instant.parse("2026-07-13T12:15:00Z"));
    }

    @Test
    void disabledCompanyAccountInvalidatesAnAlreadyIssuedTicketImmediately() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        when(users.findById(7L)).thenReturn(Optional.of(user("DISABLED", UserAccountType.COMPANY)));
        GlandarViewerSessionService sessions = new GlandarViewerSessionService();
        var issued = sessions.issue(7L, 21L, 31L, "ready-model");

        BusinessException exception = catchThrowableOfType(
            () -> new GlandarModelOutputAccessService(
                sessions, jobs, projectAccess, users, revisionSources())
                .authorizeTicket(issued.ticket()),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("GLANDAR_MODEL_OUTPUT_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(projectAccess, never()).requireAccessibleProject(7L, 21L);
        verify(jobs, never()).findById(21L, 31L);
    }

    @Test
    void collaborationExternalAccountCannotUseACompanyViewerTicket() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        when(users.findById(7L)).thenReturn(Optional.of(user("ACTIVE", UserAccountType.COLLAB_EXTERNAL)));
        GlandarViewerSessionService sessions = new GlandarViewerSessionService();
        var issued = sessions.issue(7L, 21L, 31L, "ready-model");

        BusinessException exception = catchThrowableOfType(
            () -> new GlandarModelOutputAccessService(
                sessions, jobs, projectAccess, users, revisionSources())
                .authorizeTicket(issued.ticket()),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("GLANDAR_MODEL_OUTPUT_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(projectAccess, never()).requireAccessibleProject(7L, 21L);
        verify(jobs, never()).findById(21L, 31L);
    }

    private UserAccountRepository activeUsers() {
        UserAccountRepository users = mock(UserAccountRepository.class);
        when(users.findById(7L)).thenReturn(Optional.of(user("ACTIVE", UserAccountType.COMPANY)));
        return users;
    }

    private RevisionPreviewSourceService revisionSources() {
        return mock(RevisionPreviewSourceService.class);
    }

    private UserAccount user(String status, UserAccountType accountType) {
        return new UserAccount(
            7L, "member", "hash", "成员", status, accountType,
            "13800138000", "项目部", null
        );
    }

    private AccessibleProject project(Long id) {
        return new AccessibleProject(id, "P-21", "项目", "BUILDING", "ACTIVE", "负责人", "MEMBER", "成员");
    }

    private LightweightJobRecord readyJob(Long id, Long projectId, String lightweightName) {
        return new LightweightJobRecord(
            id, projectId, 5L, 8L, "asset", "GLANDAR", 1, lightweightName, "unique",
            "READY", 100, "http://station/Tools/output/model/" + lightweightName + "/root.glt",
            true, null, null, null, 7L, Instant.parse("2026-07-13T10:00:00Z"),
            Instant.parse("2026-07-13T11:00:00Z")
        );
    }

    private LightweightJobRecord readyRevisionJob(
        Long id,
        Long projectId,
        String lightweightName,
        Long objectVersionId,
        Long revisionId
    ) {
        return new LightweightJobRecord(
            id, projectId, 5L, 8L, objectVersionId, revisionId, "asset", "GLANDAR", 1,
            lightweightName, "unique", "READY", 100,
            "http://station/Tools/output/model/" + lightweightName + "/root.glt",
            true, null, null, null, 7L, Instant.parse("2026-07-13T10:00:00Z"),
            Instant.parse("2026-07-13T11:00:00Z"));
    }
}
