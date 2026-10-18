package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import java.util.Set;

public interface CollaborationFileModelPreviewGateway {

    FileModelPreviewResult open(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    );

    FileModelPreviewResult status(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    );

    FileModelPreviewResult retry(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    );

    ProjectBimLwDashboard dashboard(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions
    );
}
