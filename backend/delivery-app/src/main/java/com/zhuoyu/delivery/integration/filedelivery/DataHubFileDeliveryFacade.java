package com.zhuoyu.delivery.integration.filedelivery;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway.ResolvedTarget;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator.Preparation;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDirectDownloadIssuer;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDownloadDecisionService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class DataHubFileDeliveryFacade {

    private static final String DOWNLOAD_PERMISSION = "DATA_STEWARD_FILE_DOWNLOAD";

    private final AuthorizationGateway authorization;
    private final UnifiedFileQueryGateway queryGateway;
    private final UnifiedFileAccessTargetGateway targetGateway;
    private final FileDeliveryCacheCoordinator coordinator;
    private final FileShareApplicationService shares;
    private final FileDeliveryQuotaService quota;
    private final FileDeliveryInternalDownloadService downloads;
    private final FileDeliveryDownloadDecisionService decisions;
    private final AssetApplicationService assets;

    public DataHubFileDeliveryFacade(
        AuthorizationGateway authorization,
        UnifiedFileQueryGateway queryGateway,
        UnifiedFileAccessTargetGateway targetGateway,
        FileDeliveryCacheCoordinator coordinator,
        FileShareApplicationService shares,
        FileDeliveryQuotaService quota,
        FileDeliveryInternalDownloadService downloads,
        FileDeliveryDownloadDecisionService decisions,
        AssetApplicationService assets
    ) {
        this.authorization = authorization;
        this.queryGateway = queryGateway;
        this.targetGateway = targetGateway;
        this.coordinator = coordinator;
        this.shares = shares;
        this.quota = quota;
        this.downloads = downloads;
        this.decisions = decisions;
        this.assets = assets;
    }

    public FileDeliveryDtos.DeliveryPreparation prepare(
        long userId,
        long projectId,
        String fileId
    ) {
        requireDownload(userId, projectId);
        ResolvedTarget before = requireDownloadableTarget(projectId, fileId);
        Preparation preparation = coordinator.prepareCurrent(
            projectId, before.internalFileId(), before.internalRevisionId(), userId
        );
        ResolvedTarget after = targetGateway.resolveCurrentInternal(
            projectId, before.internalFileId()
        );
        if (!before.equals(after)) {
            throw sourceVersionChanged();
        }
        return toDto(preparation, before);
    }

    public FileDeliveryDtos.DeliveryPreparation readPreparation(
        long userId,
        long projectId,
        String preparationId
    ) {
        requireDownload(userId, projectId);
        Preparation preparation = coordinator.read(projectId, parseUuid(preparationId));
        ResolvedTarget target = targetGateway.resolveInternal(
            projectId, preparation.fileId(), preparation.revisionId()
        );
        requireTarget(projectId, target.fileId(), target);
        return toDto(preparation, target);
    }

    public FileDeliveryDtos.ShareCreateResult createShare(
        long userId,
        long projectId,
        String fileId,
        FileDeliveryDtos.ShareCreateRequest request
    ) {
        if (request == null) {
            throw resourceNotFound();
        }
        ResolvedTarget target = requireDownloadableTarget(projectId, fileId);
        if (!Objects.equals(request.revisionId(), target.revisionId())) {
            throw sourceVersionChanged();
        }
        return shares.create(new FileShareApplicationService.CreateCommand(
            userId, projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), request.checksum(),
            request.expiresInDays(), request.maxDownloads(), "DATAHUB"
        ));
    }

    public List<FileDeliveryDtos.ShareGrant> listShares(
        long userId,
        long projectId,
        String fileId
    ) {
        ResolvedTarget target = requireDownloadableTarget(projectId, fileId);
        return shares.list(userId, projectId, target.fileId());
    }

    public FileDeliveryDtos.ShareGrant readShare(long userId, long projectId, String shareId) {
        return shares.read(userId, projectId, shareId);
    }

    public FileDeliveryDtos.ShareGrant renewShare(
        long userId,
        long projectId,
        String shareId,
        FileDeliveryDtos.ShareRenewRequest request
    ) {
        return shares.renew(userId, projectId, shareId, request);
    }

    public FileDeliveryDtos.ShareGrant revokeShare(
        long userId,
        long projectId,
        String shareId
    ) {
        return shares.revoke(userId, projectId, shareId);
    }

    public FileDeliveryDtos.CacheUsageSummary cacheUsage(long userId) {
        authorization.requireAllowed(
            userId, null, "DATA_STEWARD_OBJECT_MANAGE", "PROJECT"
        );
        return quota.usage();
    }

    public FileDeliveryDtos.AuthenticatedDownloadSession createDownloadSession(
        long userId,
        long projectId,
        String fileId,
        String idempotencyKey
    ) {
        requireDownload(userId, projectId);
        ResolvedTarget target = requireDownloadableTarget(projectId, fileId);
        return downloads.issue(new FileDeliveryInternalDownloadService.IssueCommand(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), userId, "DATAHUB", idempotencyKey
        ));
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decideDownload(
        long userId,
        long projectId,
        String fileId,
        String idempotencyKey
    ) {
        requireDownload(userId, projectId);
        ResolvedTarget target = requireDownloadableTarget(projectId, fileId);
        return decisions.decide(new FileDeliveryDownloadDecisionService.Command(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), userId, "DATAHUB", idempotencyKey
        ), command -> directGrant(assets.createFileAccessTicket(
            userId, command.fileId(), new AssetDtos.AccessTicketCreateRequest("DOWNLOAD")
        )));
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decideRevisionDownload(
        long userId,
        long projectId,
        String fileId,
        String revisionId,
        String idempotencyKey
    ) {
        requireDownload(userId, projectId);
        ResolvedTarget current = requireDownloadableTarget(projectId, fileId);
        ResolvedTarget target = targetGateway.resolveRevision(
            projectId, current.fileId(), revisionId
        );
        requireTarget(projectId, current.fileId(), target);
        if (!Objects.equals(revisionId, target.revisionId())) {
            throw resourceNotFound();
        }
        return decisions.decideRevision(new FileDeliveryDownloadDecisionService.Command(
            projectId, target.internalFileId(), target.internalRevisionId(),
            target.fileId(), target.revisionId(), userId, "DATAHUB", idempotencyKey
        ), command -> directGrant(assets.createFileRevisionDownloadTicket(
            userId, projectId, command.fileId(), command.revisionId(),
            command.objectVersionId()
        )));
    }

    private static FileDeliveryDirectDownloadIssuer.Grant directGrant(
        AssetDtos.AccessTicketResponse ticket
    ) {
        return new FileDeliveryDirectDownloadIssuer.Grant(
            ticket.accessUrl(), ticket.expiresAt(), true
        );
    }

    private static FileDeliveryDirectDownloadIssuer.Grant directGrant(
        AssetApplicationService.FixedRevisionDownloadTicket ticket
    ) {
        return new FileDeliveryDirectDownloadIssuer.Grant(
            ticket.accessUrl(), ticket.expiresAt(), true
        );
    }

    private ResolvedTarget requireDownloadableTarget(long projectId, String fileId) {
        ResolvedTarget target = targetGateway.resolveCurrentInternal(
            projectId, parseInternalFileId(fileId)
        );
        requireTarget(projectId, target.fileId(), target);
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, target.fileId());
        UnifiedFileDtos.ResourceAccess access = detail == null ? null : detail.access();
        if (access == null || access.identity() == null
            || !Objects.equals(Long.toString(projectId), access.projectId())
            || !Objects.equals(target.fileId(), access.identity().fileId())
            || !"ACTIVE".equals(access.lifecycleState())
            || !"OBJECT_STORED".equals(access.storageState())
            || access.allowedActions() == null
            || !access.allowedActions().contains(FileAction.DOWNLOAD)) {
            throw resourceNotFound();
        }
        return target;
    }

    private static long parseInternalFileId(String value) {
        try {
            long fileId = Long.parseLong(value);
            if (fileId > 0L) {
                return fileId;
            }
        } catch (RuntimeException ignored) {
            // DataHub routes use the platform's positive numeric file identifier.
        }
        throw resourceNotFound();
    }

    private void requireDownload(long userId, long projectId) {
        authorization.requireAllowed(userId, projectId, DOWNLOAD_PERMISSION, "PROJECT");
    }

    private static FileDeliveryDtos.DeliveryPreparation toDto(
        Preparation preparation,
        ResolvedTarget target
    ) {
        return new FileDeliveryDtos.DeliveryPreparation(
            preparation.preparationId().toString(), Long.toString(preparation.projectId()),
            target.fileId(), target.revisionId(), preparation.checksum(),
            preparation.state(), preparation.cacheHit(), preparation.uploadedBytes(),
            preparation.totalBytes(), preparation.progressPercent(), preparation.errorCode(),
            preparation.createdAt().toString(), preparation.updatedAt().toString()
        );
    }

    private static void requireTarget(long projectId, String fileId, ResolvedTarget target) {
        if (target == null || !Objects.equals(projectId, target.projectId())
            || !Objects.equals(fileId, target.fileId())
            || target.internalFileId() == null || target.internalFileId() <= 0L
            || target.internalRevisionId() == null || target.internalRevisionId() <= 0L
            || target.revisionId() == null || target.revisionId().isBlank()) {
            throw resourceNotFound();
        }
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException exception) {
            throw resourceNotFound();
        }
    }

    private static BusinessException sourceVersionChanged() {
        return new BusinessException(
            "SOURCE_VERSION_CHANGED", "源版本已变化，请重新操作。", HttpStatus.CONFLICT
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问。", HttpStatus.NOT_FOUND
        );
    }
}
