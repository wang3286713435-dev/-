package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionGrant;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionRequest;
import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationModelService {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BIM_UPLOAD_VERSION =
        new ProjectPermission("BIM", "UPLOAD_VERSION", DataScope.PROJECT);
    private static final ProjectPermission BIM_DOWNLOAD =
        new ProjectPermission("BIM", "DOWNLOAD", DataScope.PROJECT);
    private static final ProjectPermission BIM_MOVE_NODE =
        new ProjectPermission("BIM", "MOVE_NODE", DataScope.PROJECT);
    private static final ProjectPermission BIM_ARCHIVE =
        new ProjectPermission("BIM", "ARCHIVE", DataScope.PROJECT);
    private static final ProjectPermission BIM_RESTORE =
        new ProjectPermission("BIM", "RESTORE", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final ProjectOwnerActionGuard ownerGuard;
    private final ObjectProvider<CollaborationModelGateway> gatewayProvider;
    private final CollaborationApplicationService collaboration;
    private final AssetAccessService assetAccess;

    public CollaborationModelService(
        WorkspaceAccessService workspaceAccess,
        ProjectOwnerActionGuard ownerGuard,
        ObjectProvider<CollaborationModelGateway> gatewayProvider,
        CollaborationApplicationService collaboration,
        AssetAccessService assetAccess
    ) {
        this.workspaceAccess = workspaceAccess;
        this.ownerGuard = ownerGuard;
        this.gatewayProvider = gatewayProvider;
        this.collaboration = collaboration;
        this.assetAccess = assetAccess;
    }

    public List<CollaborationBimDtos.ModelSummary> listModels(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        List<CollaborationModelGateway.ModelRecord> records = gateway().findModels(projectId);
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        return records.stream()
            .map(record -> toSummary(context, record, null))
            .toList();
    }

    public CollaborationBimDtos.ModelSummary getModel(
        Long projectId,
        Long modelId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        CollaborationModelGateway.ModelRecord record = requireModel(context, projectId, modelId);
        return toSummary(context, record, modelId);
    }

    public List<CollaborationBimDtos.ModelRevision> listVersions(
        Long projectId,
        Long modelId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        CollaborationModelGateway.ModelRecord model = requireModel(context, projectId, modelId);
        List<CollaborationModelGateway.RevisionRecord> records = gateway().findRevisions(projectId, modelId);
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        return records.stream()
            .map(revision -> toRevision(context, model, revision, null))
            .toList();
    }

    public void addRevisionNote(
        Long projectId,
        Long modelId,
        Long revisionId,
        String workspaceToken,
        CollaborationBimDtos.AddModelRevisionNoteRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        CollaborationModelGateway.ModelRecord model = requireModel(context, projectId, modelId);
        requireRevision(context, model, projectId, modelId, revisionId);
        String content = normalizeNote(request);
        gateway().addRevisionNote(context.userId(), projectId, modelId, revisionId, content);
    }

    public CollaborationBimDtos.ModelRevision retryProcessing(
        Long projectId,
        Long modelId,
        Long revisionId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            BIM_UPLOAD_VERSION
        );
        CollaborationModelGateway.ModelRecord model = requireModel(context, projectId, modelId);
        CollaborationModelGateway.RevisionRecord current = requireRevision(
            context,
            model,
            projectId,
            modelId,
            revisionId
        );
        if (!"FAILED".equalsIgnoreCase(current.status())) {
            throw new BusinessException(
                "COLLAB_MODEL_REVISION_NOT_FAILED",
                "只有处理失败的模型版本才能重试",
                HttpStatus.CONFLICT
            );
        }
        CollaborationModelGateway.RevisionRecord retried = gateway().retryProcessing(
            context.userId(),
            projectId,
            modelId,
            revisionId
        );
        return toRevision(context, model, retried, revisionId);
    }

    public CollaborationBimDtos.AssetAccessTicket createDownloadTicket(
        Long projectId,
        Long modelId,
        Long revisionId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_DOWNLOAD);
        CollaborationModelGateway.ModelRecord model = requireModel(context, projectId, modelId);
        requireRevision(context, model, projectId, modelId, revisionId);
        AssetAccessService.IssuedTicket ticket = assetAccess.issueRevision(
            projectId,
            model.fileId(),
            revisionId,
            AssetAccessSession.Action.DOWNLOAD,
            workspaceToken
        );
        if (ticket == null
            || ticket.handle() == null
            || ticket.handle().isBlank()
            || ticket.expiresAt() == null) {
            throw resourceNotFound();
        }
        return new CollaborationBimDtos.AssetAccessTicket(ticket.handle(), ticket.expiresAt());
    }

    public IssuedViewerTicket createViewerTicket(
        Long projectId,
        Long modelId,
        Long revisionId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        CollaborationModelGateway.ModelRecord model = requireModel(context, projectId, modelId);
        CollaborationModelGateway.RevisionRecord revision = requireRevision(
            context,
            model,
            projectId,
            modelId,
            revisionId
        );
        if (!"READY".equalsIgnoreCase(revision.status())) {
            throw new BusinessException(
                "COLLAB_MODEL_REVISION_NOT_READY",
                "当前模型版本尚未准备好查看",
                HttpStatus.CONFLICT
            );
        }
        CollaborationModelGateway.ReadyViewerRecord ready = gateway().requireReadyViewer(
            projectId,
            modelId,
            revisionId
        );
        requireReadyViewerIdentity(context, model, revisionId, ready);
        ViewerSessionGrant grant = collaboration.createViewerSession(
            projectId,
            workspaceToken,
            new ViewerSessionRequest(ready.viewerTaskId())
        );
        requireValidGrant(grant, ready.viewerTaskId());
        var bootstrap = grant.bootstrap();
        return new IssuedViewerTicket(
            new CollaborationBimDtos.ViewerAccessTicket(
                bootstrap.handle(),
                revisionId,
                ready.viewerTaskId(),
                bootstrap.expiresAt()
            ),
            grant.cookieValue(),
            grant.cookiePath(),
            grant.maxAge()
        );
    }

    public CollaborationBimDtos.ModelSummary moveEngineeringNode(
        Long projectId,
        Long modelId,
        String workspaceToken,
        CollaborationBimDtos.UpdateModelEngineeringNodeRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_MOVE_NODE);
        ownerGuard.requireOwner(context);
        if (request == null) {
            throw invalidRequest("工程节点调整信息不能为空");
        }
        String reason = normalizeReason(request.reason());
        requireModel(context, projectId, modelId);
        CollaborationModelGateway.ModelRecord updated = gateway().moveEngineeringNode(
            context.userId(),
            projectId,
            modelId,
            request.sectionNodeId(),
            reason
        );
        return toSummary(context, updated, modelId);
    }

    public CollaborationBimDtos.ModelSummary archive(
        Long projectId,
        Long modelId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = requireOwnerAction(
            projectId,
            modelId,
            workspaceToken,
            BIM_ARCHIVE
        );
        CollaborationModelGateway.ModelRecord updated = gateway().archive(
            context.userId(),
            projectId,
            modelId
        );
        return toSummary(context, updated, modelId);
    }

    public CollaborationBimDtos.ModelSummary restore(
        Long projectId,
        Long modelId,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = requireOwnerAction(
            projectId,
            modelId,
            workspaceToken,
            BIM_RESTORE
        );
        CollaborationModelGateway.ModelRecord updated = gateway().restore(
            context.userId(),
            projectId,
            modelId
        );
        return toSummary(context, updated, modelId);
    }

    private WorkspaceAccessContext requireOwnerAction(
        Long projectId,
        Long modelId,
        String workspaceToken,
        ProjectPermission permission
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, permission);
        ownerGuard.requireOwner(context);
        requireModel(context, projectId, modelId);
        return context;
    }

    private void requireReadyViewerIdentity(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord model,
        Long expectedRevisionId,
        CollaborationModelGateway.ReadyViewerRecord ready
    ) {
        if (ready == null
            || ready.viewerTaskId() == null
            || !Objects.equals(model.fileId(), ready.fileId())
            || !Objects.equals(model.modelId(), ready.modelId())
            || !Objects.equals(expectedRevisionId, ready.revisionId())) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, ready.resourceProjectId());
    }

    private static void requireValidGrant(ViewerSessionGrant grant, Long expectedViewerTaskId) {
        String expectedCookiePath = grant == null || grant.bootstrap() == null
            || grant.bootstrap().handle() == null
            ? null
            : "/api/collaboration/viewer-assets/" + grant.bootstrap().handle() + "/";
        if (grant == null
            || grant.bootstrap() == null
            || grant.bootstrap().handle() == null
            || grant.bootstrap().handle().isBlank()
            || grant.bootstrap().expiresAt() == null
            || !Objects.equals(expectedViewerTaskId, grant.bootstrap().jobId())
            || grant.cookieValue() == null
            || grant.cookieValue().isBlank()
            || grant.cookiePath() == null
            || !Objects.equals(expectedCookiePath, grant.cookiePath())
            || grant.maxAge() == null
            || grant.maxAge().isNegative()
            || grant.maxAge().isZero()) {
            throw resourceNotFound();
        }
    }

    private CollaborationModelGateway.ModelRecord requireModel(
        WorkspaceAccessContext context,
        Long projectId,
        Long modelId
    ) {
        var found = gateway().findModel(projectId, modelId);
        CollaborationModelGateway.ModelRecord model = found == null
            ? null
            : found.orElse(null);
        requireModelIdentity(context, model, modelId);
        return model;
    }

    private CollaborationModelGateway.RevisionRecord requireRevision(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord model,
        Long projectId,
        Long modelId,
        Long revisionId
    ) {
        var found = gateway().findRevision(projectId, modelId, revisionId);
        CollaborationModelGateway.RevisionRecord revision = found == null
            ? null
            : found.orElse(null);
        requireRevisionIdentity(context, model, revision, revisionId);
        return revision;
    }

    private static String normalizeNote(CollaborationBimDtos.AddModelRevisionNoteRequest request) {
        String content = request == null || request.content() == null
            ? null
            : request.content().strip();
        if (content == null || content.isEmpty()) {
            throw invalidRequest("版本说明不能为空");
        }
        if (content.codePointCount(0, content.length()) > 1000) {
            throw invalidRequest("版本说明不能超过 1000 个字符");
        }
        return content;
    }

    private static String normalizeReason(String value) {
        String reason = value == null ? null : value.strip();
        if (reason == null || reason.isEmpty()) {
            throw invalidRequest("调整原因不能为空");
        }
        if (reason.codePointCount(0, reason.length()) > 1000) {
            throw invalidRequest("调整原因不能超过 1000 个字符");
        }
        return reason;
    }

    private CollaborationBimDtos.ModelRevision toRevision(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord model,
        CollaborationModelGateway.RevisionRecord revision,
        Long expectedRevisionId
    ) {
        requireRevisionIdentity(context, model, revision, expectedRevisionId);
        return new CollaborationBimDtos.ModelRevision(
            revision.revisionId(),
            revision.revisionNo(),
            revision.versionLabel(),
            revision.originalName(),
            revision.sizeBytes(),
            revision.remark(),
            revision.status(),
            revision.failureCode(),
            revision.failureMessage(),
            revision.uploadedBy(),
            revision.uploadedByName(),
            revision.uploadedAt(),
            revision.processedAt()
        );
    }

    private void requireRevisionIdentity(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord model,
        CollaborationModelGateway.RevisionRecord revision,
        Long expectedRevisionId
    ) {
        if (revision == null
            || revision.revisionId() == null
            || (expectedRevisionId != null && !Objects.equals(expectedRevisionId, revision.revisionId()))
            || !Objects.equals(model.fileId(), revision.fileId())
            || !Objects.equals(model.modelId(), revision.modelId())) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, revision.resourceProjectId());
    }

    private CollaborationBimDtos.ModelSummary toSummary(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord record,
        Long expectedModelId
    ) {
        requireModelIdentity(context, record, expectedModelId);
        CollaborationModelGateway.RevisionIdentity currentReady = requireRevisionReference(
            context,
            record,
            record.currentReadyRevision()
        );
        CollaborationModelGateway.RevisionIdentity latestUploaded = requireRevisionReference(
            context,
            record,
            record.latestUploadedRevision()
        );
        return new CollaborationBimDtos.ModelSummary(
            record.modelId(),
            record.modelName(),
            record.sectionNodeId(),
            currentReady == null ? null : currentReady.revisionId(),
            latestUploaded == null ? null : latestUploaded.revisionId(),
            record.archived()
        );
    }

    private void requireModelIdentity(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord record,
        Long expectedModelId
    ) {
        if (record == null
            || record.fileId() == null
            || record.modelId() == null
            || (expectedModelId != null && !Objects.equals(expectedModelId, record.modelId()))) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, record.resourceProjectId());
    }

    private CollaborationModelGateway.RevisionIdentity requireRevisionReference(
        WorkspaceAccessContext context,
        CollaborationModelGateway.ModelRecord model,
        CollaborationModelGateway.RevisionIdentity revision
    ) {
        if (revision == null) {
            return null;
        }
        workspaceAccess.requireResourceProject(context, revision.resourceProjectId());
        if (revision.revisionId() == null
            || !Objects.equals(model.fileId(), revision.fileId())
            || !Objects.equals(model.modelId(), revision.modelId())) {
            throw resourceNotFound();
        }
        return revision;
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException invalidRequest(String message) {
        return new BusinessException("COLLAB_MODEL_REQUEST_INVALID", message, HttpStatus.BAD_REQUEST);
    }

    private CollaborationModelGateway gateway() {
        CollaborationModelGateway gateway = gatewayProvider.getIfUnique();
        if (gateway == null) {
            throw new BusinessException(
                "COLLAB_MODEL_GATEWAY_UNAVAILABLE",
                "模型协同服务暂时不可用，请稍后重试",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return gateway;
    }

    public record IssuedViewerTicket(
        CollaborationBimDtos.ViewerAccessTicket ticket,
        String cookieValue,
        String cookiePath,
        Duration maxAge
    ) {
    }
}
