package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UnifiedFileThumbnailAccessService {

    private static final ProjectPermission FILE_PREVIEW =
        new ProjectPermission("FILE", "PREVIEW", DataScope.PROJECT);

    private final UnifiedFileQueryService queries;
    private final UnifiedFileAccessTargetGateway targets;
    private final WorkspaceAccessService workspaceAccess;
    private final FileThumbnailAccessCoordinator thumbnails;

    public UnifiedFileThumbnailAccessService(
        UnifiedFileQueryService queries,
        UnifiedFileAccessTargetGateway targets,
        WorkspaceAccessService workspaceAccess,
        FileThumbnailAccessCoordinator thumbnails
    ) {
        this.queries = queries;
        this.targets = targets;
        this.workspaceAccess = workspaceAccess;
        this.thumbnails = thumbnails;
    }

    public UnifiedFileDtos.ThumbnailAccessTicket issue(
        Long projectId,
        String fileId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, workspaceToken, FILE_PREVIEW
        );
        UnifiedFileDtos.FileDetail detail = requireDetail(
            queries.detail(projectId, workspaceToken, fileId), projectId, fileId
        );
        UnifiedFileAccessTargetGateway.ResolvedTarget target =
            targets.resolveCurrent(projectId, fileId);
        requireTarget(detail, target);
        FileThumbnailAccessCoordinator.IssuedThumbnailTicket issued = thumbnails.issue(
            new FileThumbnailAccessCoordinator.IssueRequest(
                FileThumbnailAccessCoordinator.Surface.COLLAB,
                context.userId(), context.workspaceSessionId(), context.memberId(),
                context.memberAuthVersion(), projectId, target.internalFileId(), fileId,
                target.internalRevisionId(), detail.thumbnail().revisionId(),
                detail.thumbnail().source()
            )
        );
        return new UnifiedFileDtos.ThumbnailAccessTicket(
            projectId.toString(), fileId, detail.thumbnail().revisionId(),
            issued.target().contentType(),
            "/api/collaboration/projects/" + projectId
                + "/files-v2/files/" + fileId
                + "/thumbnail-content/" + issued.token(),
            issued.expiresAt().toString()
        );
    }

    public FileThumbnailAccessCoordinator.OpenedThumbnail open(
        Long projectId,
        String fileId,
        String rawTicket,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, workspaceToken, FILE_PREVIEW
        );
        requireDetail(queries.detail(projectId, workspaceToken, fileId), projectId, fileId);
        return thumbnails.open(new FileThumbnailAccessCoordinator.OpenRequest(
            FileThumbnailAccessCoordinator.Surface.COLLAB,
            rawTicket, context.userId(), context.workspaceSessionId(), context.memberId(),
            context.memberAuthVersion(), projectId, fileId
        ));
    }

    private static UnifiedFileDtos.FileDetail requireDetail(
        UnifiedFileDtos.FileDetail detail,
        Long projectId,
        String fileId
    ) {
        if (detail == null
            || detail.access() == null
            || detail.access().identity() == null
            || !Objects.equals(projectId.toString(), detail.access().projectId())
            || !Objects.equals(fileId, detail.access().identity().fileId())
            || !"FILE".equals(detail.access().resourceType())
            || !"ACTIVE".equals(detail.access().lifecycleState())) {
            throw notAvailable();
        }
        if (detail.thumbnail() == null
            || detail.thumbnail().revisionId() == null
            || !Objects.equals(
                detail.access().identity().revisionId(), detail.thumbnail().revisionId()
            )) {
            throw notAvailable();
        }
        return detail;
    }

    private static void requireTarget(
        UnifiedFileDtos.FileDetail detail,
        UnifiedFileAccessTargetGateway.ResolvedTarget target
    ) {
        if (target == null
            || target.projectId() == null
            || target.internalFileId() == null
            || target.internalFileId() <= 0
            || target.internalRevisionId() == null
            || target.internalRevisionId() <= 0
            || !Objects.equals(target.projectId().toString(), detail.access().projectId())
            || !Objects.equals(target.fileId(), detail.access().identity().fileId())
            || !Objects.equals(target.revisionId(), detail.thumbnail().revisionId())) {
            throw versionChanged();
        }
    }

    private static BusinessException notAvailable() {
        return new BusinessException(
            "FILE_THUMBNAIL_NOT_AVAILABLE",
            "当前文件版本没有可用缩略图",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    private static BusinessException versionChanged() {
        return new BusinessException(
            "FILE_THUMBNAIL_VERSION_CHANGED",
            "文件版本或缩略图状态已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }
}
