package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerSucceededBindingMaintenanceRepository;
import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimWorkerSucceededBindingMaintenanceService {

    private static final String REASON = "STALE_SUCCEEDED_PUBLICATION_FINALIZED";

    private final BimWorkerSucceededBindingMaintenanceRepository repository;
    private final AuditLogApplicationService audit;
    private final Clock clock;

    public BimWorkerSucceededBindingMaintenanceService(
        BimWorkerSucceededBindingMaintenanceRepository repository,
        AuditLogApplicationService audit,
        Clock clock
    ) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public BimWorkerSucceededBindingMaintenanceRepository.RepairResult repair(
        BimWorkerSucceededBindingMaintenanceRepository.RepairCommand command,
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
                    "reason", REASON,
                    "idempotencyKey", command.idempotencyKey()
                )
            );
        }
        return result;
    }
}
