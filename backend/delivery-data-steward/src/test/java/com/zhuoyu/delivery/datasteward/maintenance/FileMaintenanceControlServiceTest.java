package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class FileMaintenanceControlServiceTest {
    @TempDir Path directory;

    @Test
    void anAuditIntentFailureCannotOpenAdmission() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "b".repeat(64))) {
            var audit = mock(AuditLogApplicationService.class);
            var transactions = mock(PlatformTransactionManager.class);
            when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            var service = new FileMaintenanceControlService(runtime, mock(SystemRoleApplicationService.class),
                mock(AuthorizationMutationLockService.class), audit, transactions);
            doThrow(new IllegalStateException("isolated audit failure")).when(audit).record(isNull(),
                eq("data-steward"), eq("file.maintenance.intent"), eq("FILE_MAINTENANCE"),
                eq(runtime.runId()), anyLong(), any());
            var command = new FileMaintenanceControlService.Command(runtime.runId(), runtime.buildSha256(),
                runtime.gate().snapshot().rowVersion());

            assertThatThrownBy(() -> service.resume(1L, command)).isInstanceOf(IllegalStateException.class);
            assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        }
    }

    @Test
    void anAuthorizedDrainStillClosesAdmissionWhenTheAuditIntentFails() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "c".repeat(64))) {
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
            var audit = mock(AuditLogApplicationService.class);
            var transactions = mock(PlatformTransactionManager.class);
            when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            var service = new FileMaintenanceControlService(runtime, mock(SystemRoleApplicationService.class),
                mock(AuthorizationMutationLockService.class), audit, transactions);
            doThrow(new IllegalStateException("isolated audit failure")).when(audit).record(isNull(),
                eq("data-steward"), eq("file.maintenance.intent"), eq("FILE_MAINTENANCE"),
                eq(runtime.runId()), anyLong(), any());
            var command = new FileMaintenanceControlService.Command(runtime.runId(), runtime.buildSha256(),
                runtime.gate().snapshot().rowVersion());

            assertThatThrownBy(() -> service.drain(1L, command)).isInstanceOf(RuntimeException.class);
            assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        }
    }

    @Test
    void aDrainCommitFailureStillWaitsForExistingWorkAndRejectsNewWork() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "d".repeat(64))) {
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
            var existing = runtime.gate().enter(FileWorkGate.Kind.NAS_SCAN);
            var transactions = mock(PlatformTransactionManager.class);
            when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            doThrow(new IllegalStateException("isolated commit failure")).when(transactions).commit(any());
            var service = new FileMaintenanceControlService(runtime, mock(SystemRoleApplicationService.class),
                mock(AuthorizationMutationLockService.class), mock(AuditLogApplicationService.class), transactions);
            var command = new FileMaintenanceControlService.Command(runtime.runId(), runtime.buildSha256(),
                runtime.gate().snapshot().rowVersion());
            try {
                assertThatThrownBy(() -> service.drain(1L, command)).isInstanceOf(RuntimeException.class);
                assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                assertThat(runtime.gate().snapshot().activeWork()).isEqualTo(1);
                assertThatThrownBy(() -> runtime.gate().enter(FileWorkGate.Kind.HTTP_CONTENT))
                    .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
            } finally { existing.close(); }
            assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        }
    }
    @Test
    void unknownPreviousRunExplainsWhyZeroActiveWorkCannotResume() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "a".repeat(64))) {
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
        }
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "a".repeat(64))) {
            var service = new FileMaintenanceControlService(runtime, mock(SystemRoleApplicationService.class),
                mock(AuthorizationMutationLockService.class), mock(AuditLogApplicationService.class),
                mock(PlatformTransactionManager.class));
            var status = service.status(1L);
            assertThat(status.work().activeWork()).isZero();
            assertThat(status.recoveryBlocker().code()).isEqualTo("FILE_MAINTENANCE_OUTCOME_UNPROVEN");
            assertThat(status.recoveryBlocker().message()).contains("保持关闭", "当前任务数为零");
            assertThatThrownBy(() -> runtime.gate().resume(status.work().rowVersion()))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        }
    }

}
