package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import java.util.List;
import org.springframework.stereotype.Component;

/** Shared scope for the current project statistics, governance and storage read surfaces. */
@Component
public class ProjectAssetReadScope {
    private final ProjectAuthorizationApplicationService authorization;
    private final ProjectAccessApplicationService projects;

    public ProjectAssetReadScope(ProjectAuthorizationApplicationService authorization,
                                 ProjectAccessApplicationService projects) {
        this.authorization = authorization;
        this.projects = projects;
    }

    /** Null selects legacy queries; an empty list is an authorized scope containing no projects. */
    public List<Long> resolve(Long userId, Long projectId) {
        if (!authorization.usesSimpleProjectMembership()) return null;
        authorization.requireAllowed(userId, projectId, "DATA_STEWARD_FILE_READ", "PROJECT");
        if (projectId != null) return List.of(projectId);
        // Central authorization permits a global scope only to an active system administrator.
        return projects.listAccessibleProjects(userId).stream().map(project -> project.id())
            .filter(id -> authorization.isAllowed(userId, id, "DATA_STEWARD_FILE_READ", "PROJECT")).toList();
    }
}
