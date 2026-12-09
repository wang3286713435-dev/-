package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UnifiedFileAccessService {

    private static final String CONTENT_PATH_PREFIX = "/api/collaboration/asset-content/";

    private final UnifiedFileQueryService queryService;
    private final UnifiedFileAccessTargetGateway targetGateway;
    private final AssetAccessService assetAccess;

    public UnifiedFileAccessService(
        UnifiedFileQueryService queryService,
        UnifiedFileAccessTargetGateway targetGateway,
        AssetAccessService assetAccess
    ) {
        this.queryService = queryService;
        this.targetGateway = targetGateway;
        this.assetAccess = assetAccess;
    }

    public UnifiedFileDtos.FileAccessTicket issueCurrent(
        Long projectId,
        String fileId,
        FileAction action,
        String workspaceToken
    ) {
        UnifiedFileDtos.FileDetail detail = requireAccessibleDetail(
            projectId,
            fileId,
            action,
            workspaceToken
        );
        UnifiedFileAccessTargetGateway.ResolvedTarget target =
            targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, null, target);
        if (!Objects.equals(
            detail.access().identity().revisionId(),
            target.revisionId()
        )) {
            throw targetChanged();
        }
        AssetAccessService.IssuedTicket issued = assetAccess.issueCurrent(
            projectId,
            target.internalFileId(),
            target.internalRevisionId(),
            assetAction(action),
            workspaceToken
        );
        return ticket(detail, target, action, issued);
    }

    public UnifiedFileDtos.FileAccessTicket issueRevision(
        Long projectId,
        String fileId,
        String revisionId,
        FileAction action,
        String workspaceToken
    ) {
        UnifiedFileDtos.FileDetail detail = requireAccessibleDetail(
            projectId,
            fileId,
            action,
            workspaceToken
        );
        UnifiedFileAccessTargetGateway.ResolvedTarget target =
            targetGateway.resolveRevision(projectId, fileId, revisionId);
        requireTarget(projectId, fileId, revisionId, target);
        if (target.internalRevisionId() == null) {
            throw targetChanged();
        }
        AssetAccessService.IssuedTicket issued = assetAccess.issueRevision(
            projectId,
            target.internalFileId(),
            target.internalRevisionId(),
            assetAction(action),
            workspaceToken
        );
        return ticket(detail, target, action, issued);
    }

    public void retryOfficePreview(Long projectId,String fileId,String revisionId,String workspaceToken) {
        requireAccessibleDetail(projectId,fileId,FileAction.PREVIEW,workspaceToken);
        var target=targetGateway.resolveRevision(projectId,fileId,revisionId);
        requireTarget(projectId,fileId,revisionId,target);
        if(target.internalRevisionId()==null) throw targetChanged();
        assetAccess.retryOfficePreviewRevision(projectId,target.internalFileId(),target.internalRevisionId(),workspaceToken);
    }

    private UnifiedFileDtos.FileDetail requireAccessibleDetail(
        Long projectId,
        String fileId,
        FileAction action,
        String workspaceToken
    ) {
        requireAccessAction(action);
        UnifiedFileDtos.FileDetail detail = queryService.detail(projectId, workspaceToken, fileId);
        if (detail == null
            || detail.access() == null
            || detail.access().identity() == null
            || !Objects.equals(projectId.toString(), detail.access().projectId())
            || !Objects.equals(fileId, detail.access().identity().fileId())
            || !"FILE".equals(detail.access().resourceType())
            || !"ACTIVE".equals(detail.access().lifecycleState())) {
            throw targetChanged();
        }
        if ("OBJECT_REPAIR_REQUIRED".equals(detail.access().storageState())) {
            throw new BusinessException(
                "FILE_OBJECT_REPAIR_REQUIRED",
                "对象副本需要修复，当前不能预览或下载",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (!"OBJECT_STORED".equals(detail.access().storageState())) {
            throw new BusinessException(
                "FILE_NOT_OBJECTIFIED",
                "文件尚未对象化，当前不能预览或下载",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (action == FileAction.PREVIEW
            && "UNSUPPORTED_PREVIEW".equals(String.valueOf(
                detail.access().availabilityReason()
            ))) {
            throw new BusinessException(
                "FILE_PREVIEW_UNSUPPORTED",
                "当前文件格式不支持安全在线预览，请使用下载",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (detail.access().allowedActions() == null
            || !detail.access().allowedActions().contains(action)) {
            throw new BusinessException(
                "FILE_ACTION_FORBIDDEN",
                "当前项目角色无权执行此文件操作",
                HttpStatus.FORBIDDEN
            );
        }
        return detail;
    }

    private static void requireAccessAction(FileAction action) {
        if (action != FileAction.PREVIEW && action != FileAction.DOWNLOAD) {
            throw new BusinessException(
                "FILE_ACCESS_CONTEXT_INVALID",
                "文件访问动作无效",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private static void requireTarget(
        Long projectId,
        String fileId,
        String requestedRevisionId,
        UnifiedFileAccessTargetGateway.ResolvedTarget target
    ) {
        if (target == null
            || !Objects.equals(projectId, target.projectId())
            || !Objects.equals(fileId, target.fileId())
            || (requestedRevisionId != null
                && !Objects.equals(requestedRevisionId, target.revisionId()))
            || target.internalFileId() == null
            || target.internalFileId() <= 0
            || (target.internalRevisionId() != null && target.internalRevisionId() <= 0)) {
            throw targetChanged();
        }
    }

    private static UnifiedFileDtos.FileAccessTicket ticket(
        UnifiedFileDtos.FileDetail detail,
        UnifiedFileAccessTargetGateway.ResolvedTarget target,
        FileAction action,
        AssetAccessService.IssuedTicket issued
    ) {
        if (issued == null
            || issued.handle() == null
            || issued.handle().isBlank()
            || issued.expiresAt() == null) {
            throw targetChanged();
        }
        return new UnifiedFileDtos.FileAccessTicket(
            detail.access().projectId(),
            target.fileId(),
            target.revisionId(),
            action,
            CONTENT_PATH_PREFIX + issued.handle(),
            issued.expiresAt().toString(),
            true
        );
    }

    private static AssetAccessSession.Action assetAction(FileAction action) {
        return action == FileAction.PREVIEW
            ? AssetAccessSession.Action.PREVIEW
            : AssetAccessSession.Action.DOWNLOAD;
    }

    private static BusinessException targetChanged() {
        return new BusinessException(
            "FILE_ACCESS_TARGET_CHANGED",
            "文件或版本状态已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }
}
