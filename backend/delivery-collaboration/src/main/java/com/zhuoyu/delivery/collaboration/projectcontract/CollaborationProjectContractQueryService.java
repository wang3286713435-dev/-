package com.zhuoyu.delivery.collaboration.projectcontract;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationProjectContractQueryService {

    private static final String VIEW = "PROJECT_CONTRACT:VIEW";
    private static final String MANAGE = "PROJECT_CONTRACT:MANAGE";

    private final WorkspaceAccessService workspaceAccess;
    private final AuthorizationGateway authorization;
    private final ProjectContractQueryGateway queries;

    public CollaborationProjectContractQueryService(
        WorkspaceAccessService workspaceAccess,
        AuthorizationGateway authorization,
        ProjectContractQueryGateway queries
    ) {
        this.workspaceAccess = workspaceAccess;
        this.authorization = authorization;
        this.queries = queries;
    }

    public ProjectContractProfile get(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireProjectAccess(
            projectId,
            workspaceToken
        );
        if (context.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw forbidden();
        }
        requirePermission(context.userId(), projectId, VIEW);
        boolean manageable = authorization.isAllowed(
            context.userId(),
            projectId,
            MANAGE,
            "PROJECT"
        );
        ProjectContractProfile profile = queries.findByProjectId(projectId, manageable);
        workspaceAccess.requireResourceProject(
            context,
            profile == null ? null : profile.projectId()
        );
        return profile;
    }

    private void requirePermission(Long userId, Long projectId, String permission) {
        try {
            authorization.requireAllowed(userId, projectId, permission, "PROJECT");
        } catch (BusinessException exception) {
            throw forbidden();
        }
    }

    private static BusinessException forbidden() {
        return new BusinessException(
            "PROJECT_CONTRACT_FORBIDDEN",
            "当前账号无权访问项目合同额",
            HttpStatus.FORBIDDEN
        );
    }
}
