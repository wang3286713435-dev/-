package com.zhuoyu.delivery.collaboration.workspace;

import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos;
import java.util.List;

public interface TemporaryWorkspaceGateway {
    TemporaryWorkspaceCreateResult create(Long userId, String idempotencyKey, String name);
    TemporaryWorkspaceDtos.TemporaryWorkspace read(Long projectId);
    List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> members(Long projectId);
    List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> candidates(String query, int limit);
    void setMember(Long actorId, Long projectId, Long userId, boolean assigned);
}
