package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = CollaborationUploadNotificationsConfiguration.ENABLED, havingValue = "true")
public class CollaborationUploadNotificationsController {
    public static final String BASE = "/api/collaboration/projects/{projectId}/files-v2/notifications";
    public static final String UNREAD = BASE + "/unread-count";
    public static final String READ = BASE + "/{notificationId}:read";
    private static final ProjectPermission VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private final BoundWorkspaceIdentityProvider identity;
    private final WorkspaceAccessService workspace;
    private final CollaborationUploadNotificationsGateway notifications;

    public CollaborationUploadNotificationsController(
        BoundWorkspaceIdentityProvider identity,
        WorkspaceAccessService workspace,
        CollaborationUploadNotificationsGateway notifications
    ) {
        this.identity = identity;
        this.workspace = workspace;
        this.notifications = notifications;
    }

    @GetMapping(BASE)
    @Operation(operationId = "listCollaborationFileNotifications")
    public ResponseEntity<ApiResponse<CollaborationUploadNotificationsGateway.Page>> list(
        @PathVariable String projectId,
        @RequestParam(defaultValue = "false") boolean unreadOnly,
        @RequestParam(defaultValue = "20") int limit
    ) {
        long project = positive(projectId);
        return noStore(notifications.list(employee(project), project, unreadOnly, limit));
    }

    @GetMapping(UNREAD)
    @Operation(operationId = "countCollaborationUnreadFileNotifications")
    public ResponseEntity<ApiResponse<CollaborationUploadNotificationsGateway.Count>> unread(
        @PathVariable String projectId
    ) {
        long project = positive(projectId);
        return noStore(new CollaborationUploadNotificationsGateway.Count(notifications.unreadCount(employee(project), project)));
    }

    @PatchMapping(READ)
    @Operation(operationId = "markCollaborationFileNotificationRead")
    public ResponseEntity<ApiResponse<Void>> read(
        @PathVariable String projectId,
        @PathVariable String notificationId
    ) {
        long project = positive(projectId);
        Long user = employee(project);
        notifications.markRead(user, project, positive(notificationId));
        return noStore(null);
    }

    private Long employee(long project) {
        // The standard bound identity provider enforces the cookie, exact origin and CSRF for PATCH.
        var user = identity.current().orElseThrow(() ->
            new BusinessException("COLLAB_SESSION_EXPIRED", "请重新进入项目", HttpStatus.UNAUTHORIZED));
        var context = workspace.requireBoundAccess(user.webSessionId(), user.userId(), user.accountAuthVersion(), project, VIEW);
        if (context.memberType() != MemberType.INTERNAL || !Objects.equals(context.projectId(), project)
            || !Objects.equals(context.userId(), user.userId())) {
            throw new BusinessException("CORE_AUTH_FORBIDDEN", "当前账号无权查看项目通知", HttpStatus.FORBIDDEN);
        }
        return context.userId();
    }

    private static long positive(String text) {
        try {
            if (text.matches("[1-9][0-9]{0,18}")) {
                return Long.parseLong(text);
            }
        } catch (NumberFormatException ignored) {
            // Return a stable error rather than echoing the input.
        }
        throw new BusinessException("CORE_REQUEST_INVALID", "项目或通知编号无效", HttpStatus.BAD_REQUEST);
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(body));
    }
}
