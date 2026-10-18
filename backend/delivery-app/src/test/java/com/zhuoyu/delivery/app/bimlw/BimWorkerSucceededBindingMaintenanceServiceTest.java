package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerSucceededBindingMaintenanceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BimWorkerSucceededBindingMaintenanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-29T00:00:00Z");

    @Test
    void recordsTheSuccessfulPublicationRevocationReasonWithoutStorageDetails() {
        var repository = mock(BimWorkerSucceededBindingMaintenanceRepository.class);
        var audit = mock(AuditLogApplicationService.class);
        var service = new BimWorkerSucceededBindingMaintenanceService(
            repository, audit, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var command = new BimWorkerSucceededBindingMaintenanceRepository.RepairCommand(
            6L, 505L, 3L, 6L, 4L, "a".repeat(64)
        );
        when(repository.revoke(command, NOW)).thenReturn(
            new BimWorkerSucceededBindingMaintenanceRepository.RepairResult(
                6L, true, "REVOKED"
            )
        );

        assertThat(service.repair(command, 1L).changed()).isTrue();

        verify(audit).record(
            505L, "visualization-adapter", "bim-lw-v2.worker-binding.revoked",
            "BIM_WORKER_ATTEMPT_BINDING", "6", 1L,
            Map.of(
                "jobId", 3L,
                "attemptId", 6L,
                "reason", "STALE_SUCCEEDED_PUBLICATION_FINALIZED",
                "idempotencyKey", "a".repeat(64)
            )
        );
    }
}
