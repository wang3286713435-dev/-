package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.ReviewHandoffResponse;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationTemporaryPublicationService {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaces;
    private final CollaborationTemporaryPublicationGateway gateway;

    public CollaborationTemporaryPublicationService(
        WorkspaceAccessService workspaces,
        CollaborationTemporaryPublicationGateway gateway
    ) {
        this.workspaces = Objects.requireNonNull(workspaces, "workspaces");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public TemporaryPublicationListResponse list(Long projectId, String workspaceToken) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.list(actor.userId(), actor.projectId());
    }

    public TemporaryPublicationItem create(
        Long projectId,
        String workspaceToken,
        CreateTemporaryPublicationRequest request
    ) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.create(actor.userId(), actor.projectId(), request);
    }

    public TemporaryPublicationItem extend(
        Long projectId,
        String publicationId,
        String workspaceToken,
        RenewTemporaryPublicationRequest request
    ) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.extend(actor.userId(), actor.projectId(), publicationId, request);
    }

    public TemporaryPublicationItem republish(
        Long projectId,
        String publicationId,
        String workspaceToken,
        RenewTemporaryPublicationRequest request
    ) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.republish(actor.userId(), actor.projectId(), publicationId, request);
    }

    public ReviewHandoffResponse issueReviewHandoff(Long projectId, String workspaceToken) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.issueReviewHandoff(actor.userId(), actor.projectId());
    }

    public DeleteTemporaryPublicationResult delete(
        Long projectId,
        String publicationId,
        String workspaceToken
    ) {
        WorkspaceAccessContext actor = requireInternalMember(projectId, workspaceToken);
        return gateway.delete(actor.userId(), actor.projectId(), publicationId);
    }

    private WorkspaceAccessContext requireInternalMember(Long projectId, String workspaceToken) {
        WorkspaceAccessContext actor = workspaces.requireAccess(projectId, workspaceToken, BIM_VIEW);
        if (actor.memberType() != MemberType.INTERNAL || !Objects.equals(actor.projectId(), projectId)) {
            throw new BusinessException(
                "CORE_AUTH_FORBIDDEN",
                "仅项目内部成员可操作临时项目轻量化发布流程",
                HttpStatus.FORBIDDEN
            );
        }
        return actor;
    }
}
