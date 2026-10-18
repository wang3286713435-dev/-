package com.zhuoyu.delivery.collaboration.messaging.datahub;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.ProjectSummary;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class DataHubMessagingAccessGuard {

    private static final String CHAT_VIEW = "CHAT:VIEW:PROJECT";
    private static final String PROJECT_SCOPE = "PROJECT";

    private final SecurityPrincipalAccessor principals;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;

    public DataHubMessagingAccessGuard(
        SecurityPrincipalAccessor principals,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard
    ) {
        this.principals = principals;
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.projectSpaces = projectSpaces;
        this.teamReconciliation = teamReconciliation;
        this.membershipGuard = membershipGuard;
    }

    public ReadableProjects currentReadableProjects() {
        AuthenticatedPrincipal principal = principals.requireCurrentPrincipal();
        List<AccessibleProject> accessible = Optional.ofNullable(
            projectAccess.listAccessibleProjects(principal.userId())
        ).orElseGet(List::of);
        if (accessible.isEmpty()) {
            return new ReadableProjects(principal, List.of());
        }
        List<Long> projectIds = accessible.stream()
            .map(AccessibleProject::id)
            .filter(Objects::nonNull)
            .toList();
        Set<Long> allowed = authorization.listAllowedProjectIds(
            principal.userId(),
            projectIds,
            CHAT_VIEW,
            PROJECT_SCOPE
        );
        List<ProjectAccess> result = new ArrayList<>();
        for (AccessibleProject project : accessible) {
            if (project.id() == null || !allowed.contains(project.id())) {
                continue;
            }
            try {
                result.add(requireProject(principal, project));
            } catch (BusinessException | IllegalStateException ignored) {
                // A cross-project summary omits any project that fails a live authoritative check.
            }
        }
        return new ReadableProjects(principal, result);
    }

    private ProjectAccess requireProject(
        AuthenticatedPrincipal principal,
        AccessibleProject project
    ) {
        authorization.requireAllowed(
            principal.userId(),
            project.id(),
            CHAT_VIEW,
            PROJECT_SCOPE
        );
        ProjectSpace space = projectSpaces.findByProjectId(project.id())
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(IllegalStateException::new);
        if (!Objects.equals(space.projectId(), project.id())) {
            throw new IllegalStateException("project space scope mismatch");
        }
        teamReconciliation.reconcileMemberCommitted(project.id(), principal.userId());
        ProjectMembership member = membershipGuard.requireActive(
            project.id(),
            principal.userId()
        );
        if (!Objects.equals(member.projectId(), project.id())
            || !Objects.equals(member.userId(), principal.userId())
            || member.memberType() != ProjectMembership.MemberType.INTERNAL
            || !member.isActive()) {
            throw new IllegalStateException("collaboration membership scope mismatch");
        }
        return new ProjectAccess(
            new ProjectSummary(project.id(), project.code(), project.name()),
            new WorkspaceAccessContext(
                null,
                principal.userId(),
                project.id(),
                member.id(),
                member.memberType(),
                member.authVersion(),
                null
            )
        );
    }

    public record ProjectAccess(
        ProjectSummary project,
        WorkspaceAccessContext context
    ) {
    }

    public record ReadableProjects(
        AuthenticatedPrincipal principal,
        List<ProjectAccess> projects
    ) {
        public ReadableProjects {
            projects = List.copyOf(projects);
        }
    }
}
