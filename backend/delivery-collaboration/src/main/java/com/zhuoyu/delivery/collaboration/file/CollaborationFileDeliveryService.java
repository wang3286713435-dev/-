package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationFileDeliveryService {

    private static final ProjectPermission FILE_DOWNLOAD =
        new ProjectPermission("FILE", "DOWNLOAD", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final UnifiedFileQueryGateway queryGateway;
    private final UnifiedFileAccessTargetGateway targetGateway;
    private final FileDeliveryInternalDownloadService downloads;

    public CollaborationFileDeliveryService(
        WorkspaceAccessService workspaceAccess,
        UnifiedFileQueryGateway queryGateway,
        UnifiedFileAccessTargetGateway targetGateway,
        FileDeliveryInternalDownloadService downloads
    ) {
        this.workspaceAccess = workspaceAccess;
        this.queryGateway = queryGateway;
        this.targetGateway = targetGateway;
        this.downloads = downloads;
    }

    public FileDeliveryDtos.AuthenticatedDownloadSession createDownloadSession(
        Long projectId,
        String fileId,
        String workspaceToken,
        String idempotencyKey
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, workspaceToken, FILE_DOWNLOAD
        );
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadable(projectId, fileId, detail);
        UnifiedFileAccessTargetGateway.ResolvedTarget target =
            targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, target);
        workspaceAccess.requireResourceProject(context, target.projectId());
        return downloads.issue(new FileDeliveryInternalDownloadService.IssueCommand(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), context.userId(),
            "COLLAB", idempotencyKey
        ));
    }

    private static void requireDownloadable(
        Long projectId,
        String fileId,
        UnifiedFileDtos.FileDetail detail
    ) {
        UnifiedFileDtos.ResourceAccess access = detail == null ? null : detail.access();
        if (access == null || access.identity() == null
            || !Objects.equals(projectId.toString(), access.projectId())
            || !Objects.equals(fileId, access.identity().fileId())
            || !"ACTIVE".equals(access.lifecycleState())
            || !"OBJECT_STORED".equals(access.storageState())
            || access.allowedActions() == null
            || !access.allowedActions().contains(FileAction.DOWNLOAD)) {
            throw resourceNotFound();
        }
    }

    private static void requireTarget(
        Long projectId,
        String fileId,
        UnifiedFileAccessTargetGateway.ResolvedTarget target
    ) {
        if (target == null || !Objects.equals(projectId, target.projectId())
            || !Objects.equals(fileId, target.fileId())
            || target.internalFileId() == null || target.internalFileId() <= 0L
            || target.internalRevisionId() == null || target.internalRevisionId() <= 0L
            || target.revisionId() == null || target.revisionId().isBlank()) {
            throw resourceNotFound();
        }
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
