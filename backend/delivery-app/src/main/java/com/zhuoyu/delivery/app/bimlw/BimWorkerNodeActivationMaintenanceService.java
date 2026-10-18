package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerNodeActivationMaintenancePolicy;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerNodeActivationMaintenanceRepository;
import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimWorkerNodeActivationMaintenanceService {

    private final BimWorkerNodeActivationMaintenanceRepository repository;
    private final AuditLogApplicationService audit;
    private final Clock clock;

    public BimWorkerNodeActivationMaintenanceService(
        BimWorkerNodeActivationMaintenanceRepository repository,
        AuditLogApplicationService audit,
        Clock clock
    ) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public BimWorkerNodeActivationMaintenanceRepository.ActivationResult activate(
        BimWorkerNodeActivationMaintenanceRepository.ActivationCommand command,
        Long operatorId
    ) {
        if (operatorId == null || operatorId <= 0) {
            throw new IllegalArgumentException(
                "An accountable operator is required for worker node activation"
            );
        }
        var result = repository.activate(command, clock.instant());
        if (result.changed()) {
            audit.record(
                null,
                BimWorkerNodeActivationMaintenanceRepository.MODULE,
                BimWorkerNodeActivationMaintenanceRepository.ACTION,
                "BIM_WORKER_NODE",
                String.valueOf(command.nodeId()),
                operatorId,
                Map.of(
                    "nodeId", command.nodeId(),
                    "nodeHandle", command.nodeHandle(),
                    "expectedRowVersion", command.rowVersion(),
                    "activatedRowVersion", result.rowVersion(),
                    "maxConcurrency", command.expectedMaxConcurrency(),
                    "activeCertificateCount", result.activeCertificateCount(),
                    "fromStatus", "PAUSED",
                    "toStatus", "ACTIVE",
                    "reason", BimWorkerNodeActivationMaintenancePolicy.REASON,
                    "idempotencyKey", command.idempotencyKey()
                )
            );
        }
        return result;
    }
}
