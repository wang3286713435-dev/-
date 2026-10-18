package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectOwnerActionGuard {

    private final ProjectRoleRepository roles;
    private final CoreProjectMembershipSource coreMemberships;
    private final ProjectMembershipGuard membershipGuard;

    public ProjectOwnerActionGuard(
        ProjectRoleRepository roles,
        CoreProjectMembershipSource coreMemberships,
        ProjectMembershipGuard membershipGuard
    ) {
        this.roles = roles;
        this.coreMemberships = coreMemberships;
        this.membershipGuard = membershipGuard;
    }

    public WorkspaceAccessContext requireOwner(WorkspaceAccessContext context) {
        if (context == null
            || context.projectId() == null
            || context.userId() == null
            || context.memberId() == null) {
            throw ownerRequired();
        }
        var liveMember = requireLiveMember(context);
        if (!Objects.equals(liveMember.id(), context.memberId())
            || !Objects.equals(liveMember.projectId(), context.projectId())
            || !Objects.equals(liveMember.userId(), context.userId())
            || liveMember.authVersion() != context.memberAuthVersion()
            || liveMember.memberType() != context.memberType()) {
            throw ownerRequired();
        }
        boolean collaborationOwner = roles.memberHasRole(
            context.projectId(),
            context.memberId(),
            SystemRoleCode.PROJECT_OWNER.code()
        );
        boolean authoritativeOwner = coreMemberships.isActiveProjectAdmin(
            context.projectId(),
            context.userId()
        );
        if (!collaborationOwner || !authoritativeOwner) {
            throw ownerRequired();
        }
        return context;
    }

    private ProjectMembership requireLiveMember(
        WorkspaceAccessContext context
    ) {
        try {
            return membershipGuard.requireActive(context.projectId(), context.userId());
        } catch (BusinessException exception) {
            throw ownerRequired();
        }
    }

    private static BusinessException ownerRequired() {
        return new BusinessException(
            "COLLAB_PROJECT_OWNER_REQUIRED",
            "只有当前项目负责人可以执行此操作",
            HttpStatus.FORBIDDEN
        );
    }
}
