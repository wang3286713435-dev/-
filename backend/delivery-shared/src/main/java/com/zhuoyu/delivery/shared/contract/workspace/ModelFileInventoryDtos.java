package com.zhuoyu.delivery.shared.contract.workspace;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItem;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.BrowserEntry;
import java.util.List;
import java.util.Map;

public final class ModelFileInventoryDtos {
    private ModelFileInventoryDtos() {}

    public enum ModelFileInventoryState {
        SOURCE_NOT_READY, NOT_LIGHTWEIGHTED, QUEUED, RUNNING, READY, FAILED, UNSUPPORTED
    }

    public record ModelFileInventorySummary(long total, long ifc, long rvt, long other,
        long notLightweighted, Map<String, Long> formats, Map<ModelFileInventoryState, Long> states) {}

    public record ModelFileInventoryItem(BrowserEntry file, String sourceFormat, boolean conversionSupported,
        ModelFileInventoryState state, ProjectBimLwItem conversion) {}

    public record ModelFileInventoryPage(String projectId, ModelFileInventorySummary summary,
        List<ModelFileInventoryItem> items, String nextCursor, boolean hasMore) {}
}
