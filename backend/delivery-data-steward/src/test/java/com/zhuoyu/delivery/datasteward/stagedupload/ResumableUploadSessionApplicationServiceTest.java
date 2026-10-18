package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ResumableUploadSessionApplicationServiceTest {

    private ProjectAccessApplicationService projectAccess;
    private AuthorizationGateway authorization;
    private LogicalDirectoryRepository directories;
    private ResumableUploadSessionRepository repository;
    private ResumableUploadSessionApplicationService service;

    @BeforeEach
    void setUp() {
        projectAccess = mock(ProjectAccessApplicationService.class);
        authorization = mock(AuthorizationGateway.class);
        directories = mock(LogicalDirectoryRepository.class);
        repository = mock(ResumableUploadSessionRepository.class);
        service = new ResumableUploadSessionApplicationService(
            new ResumableUploadPolicy(), projectAccess, authorization, directories, repository,
            Clock.fixed(Instant.parse("2026-08-09T12:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void preparesAnUploadOnlyAfterProjectPermissionAndDirectoryScopeAreVerified() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(directories.findById(503L, 61L)).thenReturn(java.util.Optional.of(directory()));
        when(repository.createOrFind(any())).thenReturn(preparedSession());

        var response = service.prepare(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "browser-request-1", List.of(
                new ResumableUploadSessionApplicationService.PrepareEntry(
                    61L, "图纸/平面图.pdf", "平面图.pdf", "application/pdf", 1024L, null
                )
            )
        ));

        assertThat(response.id()).isEqualTo("bf7037d0-7ddc-45b6-b809-887d50326a31");
        assertThat(response.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.entryId()).isEqualTo(81L);
            assertThat(entry.partCount()).isEqualTo(1);
            assertThat(entry.state()).isEqualTo("PREPARED");
        });
        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(directories).findById(503L, 61L);
        verify(repository).createOrFind(any());
    }

    @Test
    void rejectsAFolderEntryWhoseRelativePathDoesNotEndWithItsDeclaredName() {
        assertThatThrownBy(() -> service.prepare(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "browser-request-2", List.of(
                new ResumableUploadSessionApplicationService.PrepareEntry(
                    61L, "图纸/平面图.pdf", "结构图.pdf", "application/pdf", 1024L, null
                )
            )
        )))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting(error -> ((com.zhuoyu.delivery.shared.exception.BusinessException) error).getCode())
            .isEqualTo("UPLOAD_RELATIVE_PATH_INVALID");
    }

    @Test
    void preparesModelEntriesThroughTheSameResumableUploadSession() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(directories.findById(503L, 61L)).thenReturn(java.util.Optional.of(directory()));
        when(repository.createOrFind(any())).thenReturn(preparedSession());

        var response = service.prepare(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "browser-request-model", List.of(
                new ResumableUploadSessionApplicationService.PrepareEntry(
                    61L, "模型/结构.ifc", "结构.ifc", "application/x-step", 1024L, null
                )
            )
        ));

        assertThat(response.id()).isEqualTo("bf7037d0-7ddc-45b6-b809-887d50326a31");
        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(directories).findById(503L, 61L);
        verify(repository).createOrFind(any());
    }

    @Test
    void preparesAnExactVersionUploadWithOnlyTheVersionPermission() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(directories.findById(503L, 61L)).thenReturn(java.util.Optional.of(directory()));
        when(repository.createOrFind(any())).thenReturn(preparedSession());

        service.prepareVersion(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "browser-version-1", List.of(
                new ResumableUploadSessionApplicationService.PrepareEntry(
                    61L, null, "平面图.pdf", "application/pdf", 1024L, null
                )
            ), "CREATE_REVISION", 91L, 12L
        ));

        verify(authorization).requireAllowed(
            7L, 503L, FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT"
        );
    }

    @Test
    void bindsTheIdempotencyDigestToIntentTargetAndExpectedVersion() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(directories.findById(503L, 61L)).thenReturn(java.util.Optional.of(directory()));
        when(repository.createOrFind(any())).thenReturn(preparedSession());
        var entry = new ResumableUploadSessionApplicationService.PrepareEntry(
            61L, null, "平面图.pdf", "application/pdf", 1024L, null
        );

        service.prepare(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "same-key", List.of(entry)
        ));
        service.prepareVersion(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "same-key", List.of(entry), "CREATE_REVISION", 91L, 12L
        ));
        service.prepareVersion(new ResumableUploadSessionApplicationService.PrepareCommand(
            7L, 503L, "same-key", List.of(entry), "CREATE_REVISION", 91L, 13L
        ));

        ArgumentCaptor<ResumableUploadSessionRepository.CreateSession> commands =
            ArgumentCaptor.forClass(ResumableUploadSessionRepository.CreateSession.class);
        verify(repository, org.mockito.Mockito.times(3)).createOrFind(commands.capture());
        assertThat(commands.getAllValues())
            .extracting(ResumableUploadSessionRepository.CreateSession::requestDigest)
            .doesNotHaveDuplicates();
    }

    @Test
    void rejectsVersionIntentAtTheOrdinaryUploadEntryPoint() {
        assertThatThrownBy(() -> service.prepare(
            new ResumableUploadSessionApplicationService.PrepareCommand(
                7L, 503L, "wrong-entry", List.of(), "CREATE_REVISION", 91L, 12L
            )
        ))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting(error -> ((com.zhuoyu.delivery.shared.exception.BusinessException) error).getCode())
            .isEqualTo("UPLOAD_INTENT_INVALID");
    }

    private static AccessibleProject project() {
        return new AccessibleProject(503L, "P-503", "测试项目", "OTHER", "ACTIVE", null,
            "PROJECT_MEMBER", "项目成员");
    }

    private static LogicalDirectoryRecord directory() {
        return new LogicalDirectoryRecord(61L, 503L, null, "", "测试项目", null,
            0, "LOGICAL_OBJECT", true, "ACTIVE");
    }

    private static ResumableUploadSessionRepository.PreparedSession preparedSession() {
        return new ResumableUploadSessionRepository.PreparedSession(
            "bf7037d0-7ddc-45b6-b809-887d50326a31", 503L, 7L, "PREPARED",
            Instant.parse("2026-08-10T12:00:00Z"), List.of(
                new ResumableUploadSessionRepository.PreparedEntry(
                    81L, 1, 61L, "图纸/平面图.pdf", "平面图.pdf", "application/pdf",
                    1024L, null, ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES, 1, "PREPARED"
                )
            )
        );
    }
}
