package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2LegacyIfcMimeRepairRepository;
import org.junit.jupiter.api.Test;

class BimLwV2LegacyIfcMimeRepairServiceTest {

    private final BimLwV2LegacyIfcMimeRepairRepository repository = mock(
        BimLwV2LegacyIfcMimeRepairRepository.class
    );
    private final AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
    private final BimLwV2LegacyIfcMimeRepairService service =
        new BimLwV2LegacyIfcMimeRepairService(repository, audit);

    @Test
    void recordsAnAuditOnlyForTheFirstMutation() {
        var command = command();
        when(repository.repair(command))
            .thenReturn(new BimLwV2LegacyIfcMimeRepairRepository.RepairResult(
                1L, true, "application/ifc"
            ));

        var result = service.repair(command, 7L);

        assertThat(result.changed()).isTrue();
        verify(audit).record(
            505L, "visualization-adapter", "bim-lw-v2.legacy-ifc-mime.repaired",
            "BIM_LW_JOB", "1", 7L,
            java.util.Map.of(
                "modelId", 74L,
                "fileId", 18497L,
                "revisionId", 73341L,
                "revisionObjectId", 61964L,
                "objectVersionId", 11458L,
                "sourceMimeType", "application/ifc"
            )
        );
    }

    @Test
    void idempotentReplayDoesNotDuplicateTheAudit() {
        var command = command();
        when(repository.repair(command))
            .thenReturn(new BimLwV2LegacyIfcMimeRepairRepository.RepairResult(
                1L, false, "application/ifc"
            ));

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

    private static BimLwV2LegacyIfcMimeRepairRepository.RepairCommand command() {
        return new BimLwV2LegacyIfcMimeRepairRepository.RepairCommand(
            1L, 505L, 74L, 18497L, 73341L, 61964L, 11458L
        );
    }
}
