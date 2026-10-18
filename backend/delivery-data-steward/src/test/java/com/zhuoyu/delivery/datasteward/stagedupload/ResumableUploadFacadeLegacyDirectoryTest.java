package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ResumableUploadFacadeLegacyDirectoryTest {

    @Test
    void resolvesAProjectedLegacyDirectoryWithoutWritingBackToNas() {
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        when(directories.findActiveByPath(503L, "01_文件收发/01_图纸"))
            .thenReturn(Optional.of(new LogicalDirectoryRepository.LogicalDirectoryRecord(
                901L, 503L, 900L, "01_文件收发/01_图纸", "01_图纸", "01_文件收发",
                0, "LEGACY_NAS", false, "ACTIVE"
            )));
        when(directories.uploadDirectoryHandle(503L, 901L)).thenReturn("ldh_" + "a".repeat(64));

        ResumableUploadFacade facade = new ResumableUploadFacade(
            directories,
            mock(ResumableUploadSessionApplicationService.class),
            mock(ResumableUploadSessionRepository.class),
            mock(ResumableUploadPartApplicationService.class),
            mock(ResumableUploadFinalizationApplicationService.class),
            mock(ResumableUploadLedgerCommitService.class),
            mock(ResumableUploadSessionLifecycleApplicationService.class),
            mock(ProjectAccessApplicationService.class),
            mock(AuthorizationGateway.class),
            Clock.systemUTC()
        );

        assertThat(facade.resolveDataHubTarget(new ResumableUploadFacade.ResolveTargetRequest(
            7L, 503L, "01_文件收发/01_图纸"
        )).targetDirectoryId()).isEqualTo("ldh_" + "a".repeat(64));
    }
}
