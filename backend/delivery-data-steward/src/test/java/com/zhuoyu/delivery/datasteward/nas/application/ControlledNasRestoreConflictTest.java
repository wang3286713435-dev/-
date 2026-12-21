package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.FileRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.QuarantineRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ControlledNasRestoreConflictTest {

    @Test
    void rejectsRestoringQuarantinedFileWhenActiveFileWithSameNameExists() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService auth = mock(ProjectAuthorizationApplicationService.class);
        ControlledNasRepository repository = mock(ControlledNasRepository.class);
        ControlledNasApplicationService service = new ControlledNasApplicationService(
            projectAccess,
            auth,
            mock(AssetPathMappingRepository.class),
            repository,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            mock(StorageService.class),
            mock(LogicalDirectoryRepository.class),
            mock(FileRevisionRepository.class),
            mock(RevisionObjectBindingService.class),
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(1L, 844L)).thenReturn(new AccessibleProject(
            844L, "844", "福城南", "BUILDING", "ACTIVE", null,
            "PROJECT_ADMIN", "Project administrator"));
        when(repository.findQuarantineRecord(844L, 105L)).thenReturn(Optional.of(new QuarantineRecord(
            105L, 844L, "FILE", 149875L, 12662860L, "S(6).ifc",
            "logical-trash/abc", "S(6).ifc", "QUARANTINED", null,
            Instant.parse("2027-01-18T00:00:00Z"), 1L, 0L
        )));
        FileRecord quarantined = new FileRecord(
            149875L, "uuid-old", 844L, "S(6).ifc", "MODEL", "application/ifc",
            35913947L, "object://asset/uuid-old", "OBJECT_STORAGE", "S(6).ifc", 12662860L,
            "aaa", null, null, "V1", "QUARANTINED",
            10L, 20L, "aaa", 35913947L, "MINIO", 1L
        );
        FileRecord active = new FileRecord(
            149899L, "uuid-new", 844L, "S(6).ifc", "MODEL", "application/ifc",
            35913947L, "object://asset/uuid-new", "OBJECT_STORAGE", "S(6).ifc", 12662860L,
            "bbb", null, null, "V1", "PROCESSED",
            11L, 21L, "bbb", 35913947L, "MINIO", 2L
        );
        when(repository.findFile(844L, 149875L)).thenReturn(Optional.of(quarantined));
        when(repository.findActiveFileByDirectoryAndName(844L, 12662860L, "S(6).ifc"))
            .thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.restoreQuarantine(1L, 844L, 105L, true))
            .isInstanceOfSatisfying(BusinessException.class, ex -> {
                assertThat(ex.getCode()).isEqualTo("RESTORE_NAME_CONFLICT");
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
            });

        verify(repository, never()).restoreObjectFile(anyLong(), anyLong(), anyLong(), anyLong());
    }
}
