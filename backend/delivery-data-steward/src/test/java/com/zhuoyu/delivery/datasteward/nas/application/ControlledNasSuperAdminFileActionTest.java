package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.DirectoryCreateRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileMoveRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileRenameRequest;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.FileRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.WorkspaceRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ControlledNasSuperAdminFileActionTest {

    @Test
    void explicitRenameDenialCannotBeBypassedByLegacyProjectRole() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            authorization,
            mock(AssetPathMappingRepository.class),
            repository,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            directories,
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "PROJECT_ADMIN", "Project administrator"
        ));
        doThrow(new BusinessException(
            "CORE_PERMISSION_DENIED_BY_EXCEPTION",
            "当前账号已被单独禁用该权限",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(7L, 503L, "FILE:RENAME", "PROJECT");
        when(authorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of());
        when(repository.findFile(503L, 41L)).thenReturn(Optional.of(objectFile()));
        when(directories.findById(503L, 11L)).thenReturn(Optional.of(directory()));
        when(repository.findActiveFileByDirectoryAndName(503L, 11L, "renamed.pdf"))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.renameFile(
            7L, 503L, 41L, new FileRenameRequest("renamed.pdf", true)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("CORE_PERMISSION_DENIED_BY_EXCEPTION");
    }

    @Test
    void projectedDirectoryCapabilitiesComeFromCanonicalPermissionsInsteadOfProjectRole() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            authorization,
            mock(AssetPathMappingRepository.class),
            repository,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            directories,
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "OBSERVER", "Observer"
        ));
        when(directories.findWorkspace(503L)).thenReturn(Optional.of(new WorkspaceRecord(
            503L, 10L, "LEGACY_HYBRID", "LEGACY_COMPATIBLE", 1L, true, 1L
        )));
        when(directories.findActiveByPath(503L, "legacy")).thenReturn(Optional.of(
            new LogicalDirectoryRecord(
                11L, 503L, 10L, "legacy", "Legacy", "", 0,
                "LEGACY_NAS", false, "ACTIVE"
            )
        ));
        when(repository.findTrialConfig(503L)).thenReturn(Optional.empty());
        when(authorization.isAllowed(7L, 503L, "FILE:CREATE_DIR", "PROJECT")).thenReturn(true);
        when(authorization.isAllowed(7L, 503L, "FILE:UPLOAD", "PROJECT")).thenReturn(true);

        var status = service.getWriteTrialStatus(7L, 503L, "legacy");

        assertThat(status.writeMode()).isEqualTo("LEGACY_NAS");
        assertThat(status.logicalDirectoryId()).isEqualTo(11L);
        assertThat(status.objectPrimaryReady()).isFalse();
        assertThat(status.canWrite()).isTrue();
        assertThat(status.canUploadObject()).isTrue();
        assertThat(status.disabledReason()).isEmpty();
    }

    @Test
    void superAdminCanRenameAnObjectStoredFile() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        AuditLogApplicationService auditLog = mock(AuditLogApplicationService.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            authorization,
            mock(AssetPathMappingRepository.class),
            repository,
            auditLog,
            new ObjectMapper(),
            mock(StorageService.class),
            directories,
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "SUPER_ADMIN", "Super administrator"
        ));
        when(authorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of());
        when(repository.findFile(503L, 41L)).thenReturn(Optional.of(objectFile()));
        when(directories.findById(503L, 11L)).thenReturn(Optional.of(directory()));
        when(repository.findActiveFileByDirectoryAndName(503L, 11L, "renamed.pdf"))
            .thenReturn(Optional.empty());
        when(repository.insertOperation(
            503L, "FILE_RENAME", "FILE", 41L, 41L, null, null,
            null, null, null, "renamed.pdf", "SUCCEEDED",
            "文件已逻辑重命名，活跃对象版本和 MinIO 对象保持不变", null, null, 7L
        )).thenReturn(91L);

        var response = service.renameFile(
            7L, 503L, 41L, new FileRenameRequest("renamed.pdf", true)
        );

        assertThat(response.operationType()).isEqualTo("FILE_RENAME");
        verify(repository).updateObjectFileLogicalPosition(
            503L, 41L, 11L, "renamed.pdf", "renamed.pdf", 7L
        );
    }

    @Test
    void superAdminCanMoveAnObjectStoredFile() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            authorization,
            mock(AssetPathMappingRepository.class),
            repository,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            directories,
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "SUPER_ADMIN", "Super administrator"
        ));
        when(authorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of());
        when(repository.findFile(503L, 41L)).thenReturn(Optional.of(objectFile()));
        LogicalDirectoryRecord target = new LogicalDirectoryRecord(
            12L, 503L, 10L, "deliverables", "Deliverables", "", 0,
            "LOGICAL_OBJECT", false, "ACTIVE"
        );
        when(directories.findActiveByPath(503L, "deliverables")).thenReturn(Optional.of(target));
        when(repository.findActiveFileByDirectoryAndName(503L, 12L, "source.pdf"))
            .thenReturn(Optional.empty());

        var response = service.moveFile(
            7L, 503L, 41L, new FileMoveRequest("deliverables", true)
        );

        assertThat(response.operationType()).isEqualTo("FILE_MOVE");
        verify(repository).updateObjectFileLogicalPosition(
            503L, 41L, 12L, "source.pdf", "deliverables/source.pdf", 7L
        );
    }

    @Test
    void superAdminCreatesLogicalChildUnderLegacyProjectionWithoutMutatingNas() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        AssetPathMappingRepository pathMappings = mock(AssetPathMappingRepository.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            authorization,
            pathMappings,
            repository,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            directories,
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "SUPER_ADMIN", "Super administrator"
        ));
        LogicalDirectoryRecord projectedParent = new LogicalDirectoryRecord(
            11L, 503L, 10L, "legacy", "Legacy", "", 0,
            "LEGACY_NAS", false, "ACTIVE"
        );
        when(directories.findActiveByPath(503L, "legacy")).thenReturn(Optional.of(projectedParent));
        when(directories.insertDirectory(
            503L, 11L, "legacy/platform-folder", "platform-folder", "legacy",
            0, "LOGICAL_OBJECT", false, 7L
        )).thenReturn(12L);
        when(repository.insertOperation(
            503L, "DIRECTORY_CREATE", "DIRECTORY", 12L, null, 12L, null,
            null, null, null, "legacy/platform-folder", "SUCCEEDED",
            "逻辑文件夹已创建，未在 NAS 或 MinIO 生成空目录对象", null, null, 7L
        )).thenReturn(91L);

        var response = service.createDirectory(
            7L, 503L, new DirectoryCreateRequest("legacy", "platform-folder", true)
        );

        assertThat(response.directoryId()).isEqualTo(12L);
        assertThat(response.displayPath()).isEqualTo("legacy/platform-folder");
        verify(authorization).requireAllowed(7L, 503L, "FILE:CREATE_DIR", "PROJECT");
        verify(directories).insertDirectory(
            503L, 11L, "legacy/platform-folder", "platform-folder", "legacy",
            0, "LOGICAL_OBJECT", false, 7L
        );
        verifyNoInteractions(pathMappings);
    }

    private static FileRecord objectFile() {
        return new FileRecord(
            41L, "asset-source", 503L, "source.pdf", "DOCUMENT", "application/pdf",
            12L, "object://asset/source", "OBJECT_STORAGE", "source.pdf", 11L,
            "abc123", null, null, "V1", "PROCESSED", 301L, 401L,
            "abc123", 12L, "MINIO", 501L
        );
    }

    private static LogicalDirectoryRecord directory() {
        return new LogicalDirectoryRecord(
            11L, 503L, 10L, "", "Project 503", "", 0,
            "LOGICAL_OBJECT", true, "ACTIVE"
        );
    }
}
