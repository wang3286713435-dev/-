package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.PriorityUpdateResult;
import java.util.Set;

public interface CollaborationFileModelPreviewGateway {

    FileModelPreviewResult open(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    );

    FileModelPreviewResult status(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    );

    FileModelPreviewResult retry(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    );

    FileModelPreviewResult retry(long userId, long projectId, String fileId, Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId, String expectedJobId);

    ProjectBimLwDashboard dashboard(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions,
        boolean canManageProjectPolicy
    );

    PriorityUpdateResult prioritize(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String idempotencyKey,
        String expectedSourceRevisionId
    );

    AutomationPolicyView updateProjectPolicy(
        long userId,
        long projectId,
        AutomationPolicyUpdateRequest request,
        String idempotencyKey
    );
}
