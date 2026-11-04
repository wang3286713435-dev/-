package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.rbac.domain.PermissionGrant;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.core.io.InputStreamResource;
import org.springframework.test.util.ReflectionTestUtils;

class AssetFileAccessStreamHandoffTest {
    @Test
    void failingToMarkATicketUsedClosesTheStreamThatWasNotHandedToHttp() throws Exception {
        assertFailureClosesStream(false);
    }

    @Test
    void failingTheAccessAuditAlsoClosesTheUnhandedStream() throws Exception {
        assertFailureClosesStream(true);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void simpleModeRejectsRevokedOrCrossProjectTicketBeforeStorage(boolean crossProject) {
        var service = mock(AssetApplicationService.class, Answers.CALLS_REAL_METHODS);
        var tickets = mock(FileAccessTicketRepository.class);
        var row = mock(FileAccessTicketRepository.AccessTicketRow.class);
        var file = mock(FileAssetResponse.class);
        var authorization = mock(com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService.class);
        var permissions = mock(PermissionRepository.class);
        var storage = mock(StorageService.class);
        ReflectionTestUtils.setField(service, "fileAccessTicketRepository", tickets);
        ReflectionTestUtils.setField(service, "permissionRepository", permissions);
        ReflectionTestUtils.setField(service, "storageService", storage);
        ReflectionTestUtils.setField(service, "auditLogApplicationService", mock(AuditLogApplicationService.class));
        ReflectionTestUtils.setField(service, "projectAuthorization", authorization);
        when(authorization.usesSimpleProjectMembership()).thenReturn(true);
        when(tickets.findByTicket("old-ticket")).thenReturn(Optional.of(row));
        when(row.userId()).thenReturn(1L);
        when(row.fileId()).thenReturn(12L);
        when(row.projectId()).thenReturn(505L);
        when(row.status()).thenReturn("ACTIVE");
        when(row.action()).thenReturn("DOWNLOAD");
        when(row.expiresAt()).thenReturn(Instant.now().plusSeconds(300));
        when(file.projectId()).thenReturn(crossProject ? 506L : 505L);
        when(file.lifecycleStatus()).thenReturn("ACTIVE");
        doReturn(file).when(service).getFileById(1L,12L);
        assertThatThrownBy(() -> service.openFileAccessTicket("old-ticket"))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting("code").isEqualTo("ASSET_FILE_ACCESS_FORBIDDEN");
        org.mockito.Mockito.verifyNoInteractions(storage, permissions);
        if (!crossProject) org.mockito.Mockito.verify(authorization)
            .isAllowed(1L,505L,"DATA_STEWARD_FILE_DOWNLOAD","PROJECT");
    }

    private void assertFailureClosesStream(boolean auditFailure) throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var input = gate.openStream(() -> new ByteArrayInputStream(new byte[]{1}));
        var service = mock(AssetApplicationService.class, Answers.CALLS_REAL_METHODS);
        var tickets = mock(FileAccessTicketRepository.class);
        var row = mock(FileAccessTicketRepository.AccessTicketRow.class);
        var file = mock(FileAssetResponse.class);
        var permissions = mock(PermissionRepository.class);
        var permission = mock(PermissionGrant.class);
        var storage = mock(StorageService.class);
        var audit = mock(AuditLogApplicationService.class);
        ReflectionTestUtils.setField(service, "fileAccessTicketRepository", tickets);
        ReflectionTestUtils.setField(service, "permissionRepository", permissions);
        ReflectionTestUtils.setField(service, "storageService", storage);
        ReflectionTestUtils.setField(service, "auditLogApplicationService", audit);
        when(tickets.findByTicket("isolated-ticket")).thenReturn(Optional.of(row));
        when(row.id()).thenReturn(99L);
        when(row.userId()).thenReturn(1L);
        when(row.fileId()).thenReturn(12L);
        when(row.projectId()).thenReturn(505L);
        when(row.status()).thenReturn("ACTIVE");
        when(row.action()).thenReturn("DOWNLOAD");
        when(row.expiresAt()).thenReturn(Instant.now().plusSeconds(300));
        when(file.projectId()).thenReturn(505L);
        when(file.lifecycleStatus()).thenReturn("ACTIVE");
        when(permission.code()).thenReturn("DATA_STEWARD_FILE_DOWNLOAD");
        when(permissions.findByUserAndProject(1L, 505L)).thenReturn(List.of(permission));
        doReturn(file).when(service).getFileById(1L, 12L);
        when(storage.openReadable(any())).thenReturn(new StorageService.StoredResource(
            new InputStreamResource(input), "application/pdf", 1L, "MINIO", "OBJECT_STORED",
            "OBJECT", false, null, "HEALTHY", true, "ready"));
        var failure = new IllegalStateException("isolated handoff failure");
        if (auditFailure) {
            doThrow(failure).when(audit).record(anyLong(), anyString(), anyString(), anyString(),
                anyString(), anyLong(), anyMap());
        } else doThrow(failure).when(tickets).markUsed(99L);
        try {
            assertThatThrownBy(() -> service.openFileAccessTicket("isolated-ticket"))
                .isSameAs(failure);
            assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            assertThat(gate.snapshot().activeWork()).isZero();
        } finally { input.close(); }
    }
}
