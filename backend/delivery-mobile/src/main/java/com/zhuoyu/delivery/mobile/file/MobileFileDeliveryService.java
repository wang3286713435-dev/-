package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway.ResolvedTarget;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator.Preparation;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDirectDownloadIssuer;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDownloadDecisionService;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileFileDeliveryService {

    private final MobileUnifiedFileAccessGuard accessGuard;
    private final UnifiedFileQueryGateway queryGateway;
    private final UnifiedFileAccessTargetGateway targetGateway;
    private final FileDeliveryCacheCoordinator coordinator;
    private final FileShareApplicationService shares;
    private final FileDeliveryInternalDownloadService downloads;
    private final FileDeliveryDownloadDecisionService decisions;
    private final MobileUnifiedFileAccessService directAccess;

    public MobileFileDeliveryService(
        MobileUnifiedFileAccessGuard accessGuard,
        UnifiedFileQueryGateway queryGateway,
        UnifiedFileAccessTargetGateway targetGateway,
        FileDeliveryCacheCoordinator coordinator,
        FileShareApplicationService shares,
        FileDeliveryInternalDownloadService downloads,
        FileDeliveryDownloadDecisionService decisions,
        MobileUnifiedFileAccessService directAccess
    ) {
        this.accessGuard = Objects.requireNonNull(accessGuard, "accessGuard");
        this.queryGateway = Objects.requireNonNull(queryGateway, "queryGateway");
        this.targetGateway = Objects.requireNonNull(targetGateway, "targetGateway");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.shares = Objects.requireNonNull(shares, "shares");
        this.downloads = Objects.requireNonNull(downloads, "downloads");
        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.directAccess = Objects.requireNonNull(directAccess, "directAccess");
    }

    public FileDeliveryDtos.DeliveryPreparation prepare(
        CurrentMobileSession current,
        Long projectId,
        String fileId
    ) {
        accessGuard.require(current, projectId, FileAction.DOWNLOAD);
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget before = targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, before);
        Preparation preparation = coordinator.prepareCurrent(
            projectId,
            before.internalFileId(),
            before.internalRevisionId(),
            current.principal().userId()
        );
        ResolvedTarget after = targetGateway.resolveCurrent(projectId, fileId);
        if (!before.equals(after)
            || preparation.fileId() != before.internalFileId()
            || preparation.revisionId() != before.internalRevisionId()) {
            throw sourceVersionChanged();
        }
        return toDto(preparation, before);
    }

    public FileDeliveryDtos.DeliveryPreparation read(
        CurrentMobileSession current,
        Long projectId,
        String preparationId
    ) {
        accessGuard.require(current, projectId, FileAction.DOWNLOAD);
        Preparation preparation = coordinator.read(projectId, parsePreparationId(preparationId));
        ResolvedTarget target = targetGateway.resolveInternal(
            projectId,
            preparation.fileId(),
            preparation.revisionId()
        );
        requireTarget(projectId, target.fileId(), target);
        if (preparation.projectId() != projectId
            || preparation.fileId() != target.internalFileId()
            || preparation.revisionId() != target.internalRevisionId()) {
            throw resourceNotFound();
        }
        return toDto(preparation, target);
    }

    public FileDeliveryDtos.ShareCreateResult createShare(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        FileDeliveryDtos.ShareCreateRequest request
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        if (request == null) {
            throw resourceNotFound();
        }
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget target = targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, target);
        if (!Objects.equals(request.revisionId(), target.revisionId())) {
            throw sourceVersionChanged();
        }
        return shares.create(new FileShareApplicationService.CreateCommand(
            current.principal().userId(), projectId, target.internalFileId(),
            target.internalRevisionId(), target.fileId(), target.revisionId(),
            request.checksum(), request.expiresInDays(), request.maxDownloads(), "MOBILE"
        ));
    }

    public FileDeliveryDtos.ShareResolveResult resolveShare(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        FileDeliveryDtos.ShareCreateRequest request,
        String idempotencyKey
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        if (request == null) {
            throw resourceNotFound();
        }
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget target = targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, target);
        if (!Objects.equals(request.revisionId(), target.revisionId())) {
            throw sourceVersionChanged();
        }
        return shares.resolve(new FileShareApplicationService.ResolveCommand(
            current.principal().userId(), projectId, target.internalFileId(),
            target.internalRevisionId(), target.fileId(), target.revisionId(),
            request.checksum(), request.expiresInDays(), request.maxDownloads(), "MOBILE",
            idempotencyKey
        ));
    }

    public FileDeliveryDtos.AuthenticatedDownloadSession createDownloadSession(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        String idempotencyKey
    ) {
        accessGuard.require(current, projectId, FileAction.DOWNLOAD);
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget target = targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, target);
        return downloads.issue(new FileDeliveryInternalDownloadService.IssueCommand(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), current.principal().userId(),
            "MOBILE", idempotencyKey
        ));
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decideDownload(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        String idempotencyKey
    ) {
        accessGuard.require(current, projectId, FileAction.DOWNLOAD);
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget target = targetGateway.resolveCurrent(projectId, fileId);
        requireTarget(projectId, fileId, target);
        return decisions.decide(new FileDeliveryDownloadDecisionService.Command(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), current.principal().userId(),
            "MOBILE", idempotencyKey
        ), command -> directGrant(directAccess.issueCurrent(
            current, projectId, command.opaqueFileId(), FileAction.DOWNLOAD
        )));
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decideRevisionDownload(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        String revisionId,
        String idempotencyKey
    ) {
        accessGuard.require(current, projectId, FileAction.DOWNLOAD);
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        requireDownloadableDetail(projectId, fileId, detail);
        ResolvedTarget target = targetGateway.resolveRevision(
            projectId, fileId, revisionId
        );
        requireTarget(projectId, fileId, target);
        if (!Objects.equals(revisionId, target.revisionId())) {
            throw resourceNotFound();
        }
        return decisions.decideRevision(new FileDeliveryDownloadDecisionService.Command(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), current.principal().userId(),
            "MOBILE", idempotencyKey
        ), command -> directGrant(directAccess.issueRevision(
            current, projectId, command.opaqueFileId(), command.opaqueRevisionId(),
            FileAction.DOWNLOAD
        )));
    }

    private static FileDeliveryDirectDownloadIssuer.Grant directGrant(
        UnifiedFileDtos.FileAccessTicket ticket
    ) {
        return new FileDeliveryDirectDownloadIssuer.Grant(
            ticket.contentPath(), java.time.Instant.parse(ticket.expiresAt()),
            ticket.rangeSupported()
        );
    }

    public List<FileDeliveryDtos.ShareGrant> listShares(
        CurrentMobileSession current,
        Long projectId,
        String fileId
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        requireTarget(projectId, fileId, targetGateway.resolveCurrent(projectId, fileId));
        return shares.list(current.principal().userId(), projectId, fileId);
    }

    public FileDeliveryDtos.ShareGrant readShare(
        CurrentMobileSession current,
        Long projectId,
        String shareId
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        return shares.read(current.principal().userId(), projectId, shareId);
    }

    public FileDeliveryDtos.ShareGrant renewShare(
        CurrentMobileSession current,
        Long projectId,
        String shareId,
        FileDeliveryDtos.ShareRenewRequest request
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        return shares.renew(current.principal().userId(), projectId, shareId, request);
    }

    public FileDeliveryDtos.ShareGrant revokeShare(
        CurrentMobileSession current,
        Long projectId,
        String shareId
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        return shares.revoke(current.principal().userId(), projectId, shareId);
    }

    public FileDeliveryDtos.ShareGrant retryPreparation(
        CurrentMobileSession current,
        Long projectId,
        String shareId
    ) {
        accessGuard.require(current, projectId, FileAction.SHARE);
        return shares.retryPreparation(
            current.principal().userId(), projectId, shareId
        );
    }

    private static FileDeliveryDtos.DeliveryPreparation toDto(
        Preparation preparation,
        ResolvedTarget target
    ) {
        return new FileDeliveryDtos.DeliveryPreparation(
            preparation.preparationId().toString(),
            Long.toString(preparation.projectId()),
            target.fileId(),
            target.revisionId(),
            preparation.checksum(),
            preparation.state(),
            preparation.cacheHit(),
            preparation.uploadedBytes(),
            preparation.totalBytes(),
            preparation.progressPercent(),
            preparation.errorCode(),
            preparation.createdAt().toString(),
            preparation.updatedAt().toString()
        );
    }

    private static void requireDownloadableDetail(
        Long projectId,
        String fileId,
        UnifiedFileDtos.FileDetail detail
    ) {
        UnifiedFileDtos.ResourceAccess access = detail == null ? null : detail.access();
        UnifiedFileDtos.ResourceIdentity identity = access == null ? null : access.identity();
        if (identity == null
            || !Objects.equals(Long.toString(projectId), access.projectId())
            || !Objects.equals(fileId, identity.fileId())
            || identity.revisionId() == null
            || identity.revisionId().isBlank()) {
            throw resourceNotFound();
        }
        if (!"ACTIVE".equals(access.lifecycleState())
            || !"OBJECT_STORED".equals(access.storageState())
            || access.allowedActions() == null
            || !access.allowedActions().contains(FileAction.DOWNLOAD)) {
            throw fileActionForbidden();
        }
    }

    private static void requireTarget(Long projectId, String fileId, ResolvedTarget target) {
        if (target == null
            || !Objects.equals(projectId, target.projectId())
            || !Objects.equals(fileId, target.fileId())
            || target.revisionId() == null
            || target.revisionId().isBlank()
            || target.internalFileId() == null
            || target.internalFileId() <= 0L
            || target.internalRevisionId() == null
            || target.internalRevisionId() <= 0L) {
            throw resourceNotFound();
        }
    }

    private static UUID parsePreparationId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException exception) {
            throw preparationNotFound();
        }
    }

    private static BusinessException sourceVersionChanged() {
        return new BusinessException(
            "SOURCE_VERSION_CHANGED",
            "源版本已变化，请重新准备下载。",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException fileActionForbidden() {
        return new BusinessException(
            "FILE_ACTION_FORBIDDEN",
            "当前项目角色无权下载该文件。",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问。",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException preparationNotFound() {
        return new BusinessException(
            "FILE_DELIVERY_PREPARATION_NOT_FOUND",
            "文件交付任务不存在或已无权访问。",
            HttpStatus.NOT_FOUND
        );
    }
}
