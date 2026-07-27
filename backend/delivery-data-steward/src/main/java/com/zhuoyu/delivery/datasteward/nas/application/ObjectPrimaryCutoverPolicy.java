package com.zhuoyu.delivery.datasteward.nas.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ObjectPrimaryCutoverPolicy {

    public Decision evaluate(Input input) {
        List<String> blockers = new ArrayList<>();
        if (input == null || !input.workspacePresent()) {
            blockers.add("OBJECT_PRIMARY_WORKSPACE_MISSING");
            return new Decision(false, false, 0L, List.copyOf(blockers));
        }

        boolean alreadyCutOver = "OBJECT_PRIMARY".equalsIgnoreCase(input.storageMode())
            && "READY".equalsIgnoreCase(input.workspaceStatus());
        if (input.directoryConflictCount() > 0) {
            blockers.add("LOGICAL_DIRECTORY_CONFLICT");
        }
        if (input.unmappedFileCount() > 0) {
            blockers.add("LOGICAL_DIRECTORY_MAPPING_MISSING");
        }
        long currentGeneration = Math.max(0L, input.currentGeneration());
        return new Decision(
            blockers.isEmpty(),
            alreadyCutOver,
            alreadyCutOver ? currentGeneration : currentGeneration + 1L,
            List.copyOf(blockers)
        );
    }

    public record Input(
        boolean workspacePresent,
        String storageMode,
        String workspaceStatus,
        long currentGeneration,
        long objectStoredCount,
        long nasOnlyCount,
        long repairRequiredCount,
        long directoryConflictCount,
        long unmappedFileCount
    ) {
    }

    public record Decision(
        boolean eligible,
        boolean alreadyCutOver,
        long nextGeneration,
        List<String> blockerCodes
    ) {
    }
}
