package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ControlledNasSuperAdminFileActionTest {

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
    void superAdminFileGrantDoesNotEnableLegacyNasMutation() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            mock(ProjectAuthorizationApplicationService.class),
            mock(AssetPathMappingRepository.class),
            mock(ControlledNasRepository.class),
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            mock(LogicalDirectoryRepository.class),
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "SUPER_ADMIN", "Super administrator"
        ));

        assertThatThrownBy(() -> service.createDirectory(
            7L, 503L, new DirectoryCreateRequest("", "legacy-folder", true)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("NAS_WRITE_FORBIDDEN");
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
