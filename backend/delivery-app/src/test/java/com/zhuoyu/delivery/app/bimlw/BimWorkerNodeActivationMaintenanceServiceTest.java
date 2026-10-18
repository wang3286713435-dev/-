package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerNodeActivationMaintenanceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BimWorkerNodeActivationMaintenanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-29T06:00:00Z");

    @Test
    void recordsTheExactActivationWithoutCertificateOrStorageCoordinates() {
        var repository = mock(BimWorkerNodeActivationMaintenanceRepository.class);
        var audit = mock(AuditLogApplicationService.class);
        var service = new BimWorkerNodeActivationMaintenanceService(
            repository, audit, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        String handle = "bimnode_" + "a".repeat(64);
        var command = new BimWorkerNodeActivationMaintenanceRepository.ActivationCommand(
            2L, handle, 13250L, 1, "c".repeat(64)
        );
        when(repository.activate(command, NOW)).thenReturn(
            new BimWorkerNodeActivationMaintenanceRepository.ActivationResult(
                2L, handle, true, "ACTIVE", 13251L, 1
            )
        );

        assertThat(service.activate(command, 1L).changed()).isTrue();

        verify(audit).record(
            null,
            "visualization-adapter",
            "bim-lw-v2.worker-node.activated",
            "BIM_WORKER_NODE",
            "2",
            1L,
            Map.of(
                "nodeId", 2L,
                "nodeHandle", handle,
                "expectedRowVersion", 13250L,
                "activatedRowVersion", 13251L,
                "maxConcurrency", 1,
                "activeCertificateCount", 1,
                "fromStatus", "PAUSED",
                "toStatus", "ACTIVE",
                "reason", "CONTROLLED_TRIAL_ENABLEMENT",
                "idempotencyKey", "c".repeat(64)
            )
        );
    }
}
