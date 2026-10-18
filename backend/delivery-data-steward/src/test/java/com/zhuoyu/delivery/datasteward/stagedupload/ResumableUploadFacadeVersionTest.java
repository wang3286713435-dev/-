package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ResumableUploadFacadeVersionTest {

    @Test
    void bindsThePreparedEntryToOneExactFileAndRowVersion() {
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        ResumableUploadSessionApplicationService sessions = mock(
            ResumableUploadSessionApplicationService.class
        );
        ResumableUploadSessionRepository repository = mock(
            ResumableUploadSessionRepository.class
        );
        when(directories.requireUploadDirectoryId(503L, "cdh_target")).thenReturn(61L);
        when(sessions.prepareVersion(any())).thenReturn(
            new ResumableUploadSessionApplicationService.PreparedUploadSession(
                "bf7037d0-7ddc-45b6-b809-887d50326a31", "PREPARED",
                Instant.parse("2026-08-17T00:00:00Z"),
                List.of(new ResumableUploadSessionApplicationService.PreparedUploadEntry(
                    81L, 1, 1, 32L * 1024L * 1024L, "PREPARED"
                ))
            )
        );

        ResumableUploadFacade facade = new ResumableUploadFacade(
            directories, sessions, repository,
            mock(ResumableUploadPartApplicationService.class),
            mock(ResumableUploadFinalizationApplicationService.class),
            mock(ResumableUploadLedgerCommitService.class),
            mock(ResumableUploadSessionLifecycleApplicationService.class),
            mock(ProjectAccessApplicationService.class), mock(AuthorizationGateway.class),
            Clock.systemUTC()
        );

        var result = facade.prepareVersion(new ResumableUploadFacade.VersionPrepareRequest(
            7L, 503L, "version-upload-001", 91L, 12L,
            new ResumableUploadFacade.PrepareEntryRequest(
                "cdh_target", null, "图纸.pdf", "application/pdf", 100L,
                "a".repeat(64)
            )
        ));

        assertThat(result.sessionId()).isEqualTo("bf7037d0-7ddc-45b6-b809-887d50326a31");
        verify(repository).bindVersionTarget(
            503L, 7L, "bf7037d0-7ddc-45b6-b809-887d50326a31", 1, 91L, 12L
        );
        ArgumentCaptor<ResumableUploadSessionApplicationService.PrepareCommand> command =
            ArgumentCaptor.forClass(ResumableUploadSessionApplicationService.PrepareCommand.class);
        verify(sessions).prepareVersion(command.capture());
        assertThat(command.getValue().uploadIntent()).isEqualTo("CREATE_REVISION");
        assertThat(command.getValue().targetFileId()).isEqualTo(91L);
        assertThat(command.getValue().expectedTargetFileRowVersion()).isEqualTo(12L);
    }
}
