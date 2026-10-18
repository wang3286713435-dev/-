package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.ObjectPrimaryCutoverRequest;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.CutoverInventory;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.WorkspaceRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ObjectPrimaryCutoverApplicationServiceTest {

    @Mock
    private ProjectAccessApplicationService projectAccess;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private LogicalDirectoryRepository repository;
    @Mock
    private AuditLogApplicationService auditLog;

    private ObjectPrimaryCutoverApplicationService service;

    @BeforeEach
    void setUp() {
        service = new ObjectPrimaryCutoverApplicationService(
            projectAccess,
            systemRoles,
            repository,
            new ObjectPrimaryCutoverPolicy(),
            auditLog
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
    }

    @Test
    void executesMetadataOnlyCutoverWithResidualNasOnlyFiles() {
        WorkspaceRecord workspace = workspace(3L, 9L);
        CutoverInventory inventory = new CutoverInventory(100L, 80L, 19L, 1L, 0L, 0L);
        when(repository.lockWorkspace(503L)).thenReturn(Optional.of(workspace));
        when(repository.readCutoverInventory(503L)).thenReturn(inventory);
        when(repository.promoteWorkspace(503L, 3L, 4L, 7L)).thenReturn(true);
        when(repository.findWorkspace(503L)).thenReturn(Optional.of(
            new WorkspaceRecord(503L, 11L, "OBJECT_PRIMARY", "READY", 4L, true, 10L)));

        var response = service.execute(7L, 503L, new ObjectPrimaryCutoverRequest(true, 3L));

        assertThat(response.eligible()).isTrue();
        assertThat(response.objectStoredCount()).isEqualTo(80L);
        assertThat(response.nasOnlyCount()).isEqualTo(19L);
        assertThat(response.cutoverGeneration()).isEqualTo(4L);
        InOrder order = inOrder(repository);
        order.verify(repository).lockCutoverSourceRows(503L);
        order.verify(repository).lockWorkspace(503L);
        order.verify(repository).readCutoverInventory(503L);
        order.verify(repository).promoteDirectoriesToLogicalObject(503L, 7L);
        order.verify(repository).bindFilesToLogicalDirectories(503L, 7L);
        order.verify(repository).promoteWorkspace(503L, 3L, 4L, 7L);
        verify(systemRoles).requireSuperAdmin(7L);
    }

    @Test
    void staleGenerationFailsBeforeAnyLedgerMutation() {
        when(repository.lockWorkspace(503L)).thenReturn(Optional.of(workspace(5L, 12L)));

        assertThatThrownBy(() -> service.execute(
            7L, 503L, new ObjectPrimaryCutoverRequest(true, 4L)))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("状态已变化");

        verify(repository, never()).promoteDirectoriesToLogicalObject(503L, 7L);
        verify(repository, never()).bindFilesToLogicalDirectories(503L, 7L);
        verify(repository, never()).promoteWorkspace(503L, 4L, 5L, 7L);
    }

    @Test
    void locksSourceRowsBeforeWorkspaceToMatchTheV82TriggerLockOrder() {
        when(repository.lockWorkspace(503L)).thenReturn(Optional.of(workspace(5L, 12L)));

        assertThatThrownBy(() -> service.execute(
            7L, 503L, new ObjectPrimaryCutoverRequest(true, 4L)))
            .isInstanceOf(BusinessException.class);

        InOrder order = inOrder(repository);
        order.verify(repository).lockCutoverSourceRows(503L);
        order.verify(repository).lockWorkspace(503L);
    }

    private static WorkspaceRecord workspace(long generation, long rowVersion) {
        return new WorkspaceRecord(
            503L,
            11L,
            "LEGACY_HYBRID",
            "LEGACY_COMPATIBLE",
            generation,
            true,
            rowVersion
        );
    }

    private static AccessibleProject project() {
        return new AccessibleProject(
            503L, "503", "测试项目", "BUILDING", "ACTIVE", null,
            "PROJECT_ADMIN", "项目管理员"
        );
    }
}
