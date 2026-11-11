package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.workspace.ModelFileInventoryDtos.ModelFileInventoryPage;
import java.util.Set;

public interface ModelFileInventoryGateway {
    ModelFileInventoryPage read(long userId, long projectId, String cursor, int limit, String query,
        String format, Set<ModelPreviewAction> actions);
}
