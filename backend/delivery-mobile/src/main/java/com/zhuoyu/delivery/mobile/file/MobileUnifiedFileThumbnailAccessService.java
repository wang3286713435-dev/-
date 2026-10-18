package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileUnifiedFileThumbnailAccessService {

    private final MobileUnifiedFileAccessGuard accessGuard;
    private final UnifiedFileQueryGateway queries;
    private final UnifiedFileAccessTargetGateway targets;
    private final FileThumbnailAccessCoordinator thumbnails;

    public MobileUnifiedFileThumbnailAccessService(
        MobileUnifiedFileAccessGuard accessGuard,
        UnifiedFileQueryGateway queries,
        UnifiedFileAccessTargetGateway targets,
        FileThumbnailAccessCoordinator thumbnails
    ) {
        this.accessGuard = accessGuard;
        this.queries = queries;
        this.targets = targets;
        this.thumbnails = thumbnails;
    }

    public UnifiedFileDtos.ThumbnailAccessTicket issue(
        CurrentMobileSession current,
        Long projectId,
        String fileId
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.PREVIEW);
        UnifiedFileDtos.FileDetail detail = requireDetail(
            queries.detail(projectId, fileId), projectId, fileId
        );
        UnifiedFileAccessTargetGateway.ResolvedTarget target =
            targets.resolveCurrent(projectId, fileId);
        requireTarget(detail, target);
        FileThumbnailAccessCoordinator.IssuedThumbnailTicket issued = thumbnails.issue(
            new FileThumbnailAccessCoordinator.IssueRequest(
                FileThumbnailAccessCoordinator.Surface.MOBILE,
                context.userId(), current.session().sessionId(), context.memberId(),
                context.memberAuthVersion(), projectId, target.internalFileId(), fileId,
                target.internalRevisionId(), detail.thumbnail().revisionId(),
                detail.thumbnail().source()
            )
        );
        return new UnifiedFileDtos.ThumbnailAccessTicket(
            projectId.toString(), fileId, detail.thumbnail().revisionId(),
            issued.target().contentType(),
            "/api/mobile/v1/projects/" + projectId
                + "/files-v2/files/" + fileId
                + "/thumbnail-content/" + issued.token(),
            issued.expiresAt().toString()
        );
    }

    public FileThumbnailAccessCoordinator.OpenedThumbnail open(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        String rawTicket
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.PREVIEW);
        requireDetail(queries.detail(projectId, fileId), projectId, fileId);
        return thumbnails.open(new FileThumbnailAccessCoordinator.OpenRequest(
            FileThumbnailAccessCoordinator.Surface.MOBILE,
            rawTicket, context.userId(), current.session().sessionId(), context.memberId(),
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
