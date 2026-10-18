package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerStaleBindingMaintenanceRepository;
import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimWorkerStaleBindingMaintenanceService {

    private final BimWorkerStaleBindingMaintenanceRepository repository;
    private final AuditLogApplicationService audit;
    private final Clock clock;

    public BimWorkerStaleBindingMaintenanceService(
        BimWorkerStaleBindingMaintenanceRepository repository,
        AuditLogApplicationService audit,
        Clock clock
    ) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public BimWorkerStaleBindingMaintenanceRepository.RepairResult repair(
        BimWorkerStaleBindingMaintenanceRepository.RepairCommand command,
        Long operatorId
    ) {
        var result = repository.revoke(command, clock.instant());
        if (result.changed()) {
            audit.record(
                command.projectId(),
                "visualization-adapter",
                "bim-lw-v2.worker-binding.revoked",
                "BIM_WORKER_ATTEMPT_BINDING",
                String.valueOf(command.bindingId()),
                operatorId,
                Map.of(
                    "jobId", command.jobId(),
                    "attemptId", command.attemptId(),
                    "reason", "STALE_TERMINAL_CLEANUP_ACKNOWLEDGED",
                    "idempotencyKey", command.idempotencyKey()
                )
            );
        }
        return result;
    }
}
