package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerStaleBindingMaintenanceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class BimWorkerStaleBindingMaintenanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-14T00:00:00Z");
    private final BimWorkerStaleBindingMaintenanceRepository repository = mock(
        BimWorkerStaleBindingMaintenanceRepository.class
    );
    private final AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
    private final BimWorkerStaleBindingMaintenanceService service =
        new BimWorkerStaleBindingMaintenanceService(
            repository, audit, Clock.fixed(NOW, ZoneOffset.UTC)
        );

    @Test
    void recordsTheExactBindingRevocationWithoutStorageLocations() {
        var command = command();
        when(repository.revoke(command, NOW)).thenReturn(
            new BimWorkerStaleBindingMaintenanceRepository.RepairResult(
                1L, true, "REVOKED"
            )
        );

        assertThat(service.repair(command, 7L).changed()).isTrue();

        verify(audit).record(
            505L, "visualization-adapter", "bim-lw-v2.worker-binding.revoked",
            "BIM_WORKER_ATTEMPT_BINDING", "1", 7L,
            java.util.Map.of(
                "jobId", 1L,
                "attemptId", 1L,
                "reason", "STALE_TERMINAL_CLEANUP_ACKNOWLEDGED",
                "idempotencyKey", "a".repeat(64)
            )
        );
    }

    @Test
    void idempotentReplayDoesNotDuplicateTheApplicationAudit() {
        var command = command();
        when(repository.revoke(command, NOW)).thenReturn(
            new BimWorkerStaleBindingMaintenanceRepository.RepairResult(
                1L, false, "REVOKED"
            )
        );

        assertThat(service.repair(command, 7L).changed()).isFalse();

        verify(audit, never()).record(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyMap()
        );
    }

    private static BimWorkerStaleBindingMaintenanceRepository.RepairCommand command() {
        return new BimWorkerStaleBindingMaintenanceRepository.RepairCommand(
            1L, 505L, 1L, 1L, 0L, "a".repeat(64)
        );
    }
}
