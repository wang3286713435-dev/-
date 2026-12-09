package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationRelatedFilesService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_UPLOAD =
        new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final ProjectRoleRepository projectRoles;
    private final RelatedFilesGateway gateway;

    public CollaborationRelatedFilesService(
        WorkspaceAccessService workspaceAccess,
        ProjectRoleRepository projectRoles,
        RelatedFilesGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.projectRoles = projectRoles;
        this.gateway = gateway;
    }

    public RelatedFilesGateway.RelatedFilesPage list(
        Long projectId,
        String workspaceToken,
        String fileId,
        int limit,
        String cursor
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, workspaceToken, FILE_VIEW
        );
        boolean editable = context.memberType() == ProjectMembership.MemberType.INTERNAL
            && projectRoles.findEffectivePermissions(context.projectId(), context.memberId())
                .stream()
                .anyMatch(permission -> permission.covers(FILE_UPLOAD));
        return gateway.list(
            projectId,
            requireFileId(fileId),
            editable,
            normalizeLimit(limit),
            normalizeCursor(cursor)
        );
    }

    public void add(
        Long projectId,
        String workspaceToken,
        String fileId,
        String relatedFileId
    ) {
        requireInternalUploadAccess(projectId, workspaceToken);
        String source = requireFileId(fileId);
        String target = requireFileId(relatedFileId);
        rejectSelfLink(source, target);
        gateway.add(projectId, source, target);
    }

    public void remove(
        Long projectId,
        String workspaceToken,
        String fileId,
        String relatedFileId
    ) {
        requireInternalUploadAccess(projectId, workspaceToken);
        String source = requireFileId(fileId);
        String target = requireFileId(relatedFileId);
        rejectSelfLink(source, target);
        gateway.remove(projectId, source, target);
    }

    private void requireInternalUploadAccess(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, workspaceToken, FILE_UPLOAD
        );
        if (context.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw new BusinessException(
                "FILE_ACTION_FORBIDDEN",
                "当前成员不能执行该文件操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static String normalizeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        return cursor.trim();
    }

    private static String requireFileId(String fileId) {
        if (fileId == null || fileId.isBlank() || fileId.length() > 256) {
            throw invalidContext("文件标识无效，请刷新后重试");
        }
        return fileId.trim();
    }

    private static void rejectSelfLink(String fileId, String relatedFileId) {
        if (Objects.equals(fileId, relatedFileId)) {
            throw invalidContext("不能将文件关联到自身");
        }
    }

    private static BusinessException invalidContext(String message) {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            message,
            HttpStatus.BAD_REQUEST
        );
    }
}
