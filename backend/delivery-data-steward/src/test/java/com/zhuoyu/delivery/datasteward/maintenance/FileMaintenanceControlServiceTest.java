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
}
