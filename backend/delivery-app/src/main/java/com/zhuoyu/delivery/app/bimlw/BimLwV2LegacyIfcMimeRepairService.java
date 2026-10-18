package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2LegacyIfcMimeRepairRepository;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimLwV2LegacyIfcMimeRepairService {

    private final BimLwV2LegacyIfcMimeRepairRepository repository;
    private final AuditLogApplicationService audit;

    public BimLwV2LegacyIfcMimeRepairService(
        BimLwV2LegacyIfcMimeRepairRepository repository,
        AuditLogApplicationService audit
    ) {
        this.repository = repository;
        this.audit = audit;
    }

    @Transactional
    public BimLwV2LegacyIfcMimeRepairRepository.RepairResult repair(
        BimLwV2LegacyIfcMimeRepairRepository.RepairCommand command,
        Long operatorId
    ) {
        var result = repository.repair(command);
        if (result.changed()) {
            audit.record(
                command.projectId(),
                "visualization-adapter",
                "bim-lw-v2.legacy-ifc-mime.repaired",
                "BIM_LW_JOB",
                String.valueOf(command.jobId()),
                operatorId,
                Map.of(
                    "modelId", command.modelId(),
                    "fileId", command.fileId(),
                    "revisionId", command.revisionId(),
                    "revisionObjectId", command.revisionObjectId(),
                    "objectVersionId", command.objectVersionId(),
                    "sourceMimeType", result.sourceMimeType()
                )
            );
        }
        return result;
    }
}
