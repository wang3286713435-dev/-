package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.swagger.v3.oas.annotations.Operation;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = CollaborationModelActivityConfiguration.ENABLED, havingValue = "true")
public class CollaborationModelActivityController {
    public static final String PATH = "/api/collaboration/projects/{projectId}/bim-lw/activity";
    private static final ProjectPermission VIEW = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private final BoundWorkspaceIdentityProvider identity;
    private final WorkspaceAccessService access;
    private final CollaborationModelActivityGateway activity;

    public CollaborationModelActivityController(
        BoundWorkspaceIdentityProvider identity,
        WorkspaceAccessService access,
        CollaborationModelActivityGateway activity
    ) {
        this.identity = identity;
        this.access = access;
        this.activity = activity;
    }

    @GetMapping(PATH)
    @Operation(operationId = "listCollaborationModelActivity")
    public ResponseEntity<ApiResponse<CollaborationModelActivityGateway.Page>> list(
        @PathVariable String projectId,
        @RequestParam(defaultValue = "20") int limit
    ) {
        long project = parseProject(projectId);
        int safeLimit = Math.max(1, Math.min(20, limit));
        var user = identity.current().orElseThrow(() ->
            new BusinessException("COLLAB_SESSION_EXPIRED", "请重新进入项目", HttpStatus.UNAUTHORIZED));
        WorkspaceAccessContext scope;
        boolean includeBim = true;
        try {
            scope = access.requireBoundAccess(
                user.webSessionId(), user.userId(), user.accountAuthVersion(), project, VIEW
            );
        } catch (BusinessException forbidden) {
            if (forbidden.getStatus() != HttpStatus.FORBIDDEN) {
                throw forbidden;
            }
            scope = access.requireBoundAccess(
                user.webSessionId(), user.userId(), user.accountAuthVersion(), project, FILE_VIEW
            );
            includeBim = false;
        }
        if (scope.memberType() != MemberType.INTERNAL || !Objects.equals(scope.projectId(), project)
                || !Objects.equals(scope.userId(), user.userId())) {
            throw new BusinessException("CORE_AUTH_FORBIDDEN", "当前账号无权查看项目活动", HttpStatus.FORBIDDEN);
        }
        var page = includeBim
            ? activity.list(user.userId(), project, safeLimit)
            : activity.listFileQueue(user.userId(), project, safeLimit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(page));
    }

    private static long parseProject(String project) {
        try {
            if (project.matches("[1-9][0-9]{0,18}")) return Long.parseLong(project);
        } catch (NumberFormatException ignored) {
            // Do not return the attempted project ID in an error.
        }
        throw new BusinessException("CORE_REQUEST_INVALID", "项目编号无效", HttpStatus.BAD_REQUEST);
    }
}
