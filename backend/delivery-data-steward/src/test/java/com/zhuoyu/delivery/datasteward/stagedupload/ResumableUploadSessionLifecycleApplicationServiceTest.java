package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ResumableUploadSessionLifecycleApplicationServiceTest {

    @Test
    void rejectsMissingLifecycleActionsAsABusinessRequestError() {
        ResumableUploadSessionLifecycleApplicationService service =
            new ResumableUploadSessionLifecycleApplicationService(
                mock(ProjectAccessApplicationService.class), mock(AuthorizationGateway.class),
                mock(ResumableUploadSessionRepository.class), Clock.systemUTC()
            );

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.changeState(
            new ResumableUploadSessionLifecycleApplicationService.ChangeStateCommand(
                7L, 503L, "bf7037d0-7ddc-45b6-b809-887d50326a31", null
            )
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_SESSION_ACTION_INVALID");
    }

    @Test
    void pausesOnlyAfterProjectAndUploadPermissionAreRechecked() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ResumableUploadSessionRepository repository = mock(ResumableUploadSessionRepository.class);
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.changeSessionState(503L, 7L, "bf7037d0-7ddc-45b6-b809-887d50326a31", "PAUSED", now))
            .thenReturn("PAUSED");
        ResumableUploadSessionLifecycleApplicationService service =
            new ResumableUploadSessionLifecycleApplicationService(
                projectAccess, authorization, repository, Clock.fixed(now, ZoneOffset.UTC)
            );

        String state = service.changeState(new ResumableUploadSessionLifecycleApplicationService.ChangeStateCommand(
            7L, 503L, "bf7037d0-7ddc-45b6-b809-887d50326a31", "PAUSE"
        ));

        org.assertj.core.api.Assertions.assertThat(state).isEqualTo("PAUSED");
        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(repository).changeSessionState(
            eq(503L), eq(7L), eq("bf7037d0-7ddc-45b6-b809-887d50326a31"), eq("PAUSED"), eq(now)
        );
    }

    private static AccessibleProject project() {
        return new AccessibleProject(503L, "P-503", "测试项目", "OTHER", "ACTIVE", null,
            "PROJECT_MEMBER", "项目成员");
    }
}
