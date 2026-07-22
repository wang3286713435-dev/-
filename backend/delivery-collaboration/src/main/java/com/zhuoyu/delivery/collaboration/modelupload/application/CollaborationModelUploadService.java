package com.zhuoyu.delivery.collaboration.modelupload.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationProtocol;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationModelUploadService {

    private static final Duration UPLOAD_TTL = Duration.ofMinutes(15);
    private static final ProjectPermission BIM_CREATE =
        new ProjectPermission("BIM", "CREATE", DataScope.PROJECT);
    private static final ProjectPermission BIM_UPLOAD_VERSION =
        new ProjectPermission("BIM", "UPLOAD_VERSION", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final JdbcModelUploadSessionRepository repository;
    private final ModelUploadTargetGateway targets;
    private final ModelUploadFinalizationGateway finalization;
    private final StagedUploadApplicationService stagedUploads;
    private final CollaborationTokenCodec tokenCodec;
    private final ModelUploadRequestDigest requestDigest;
    private final Clock clock;

    @Autowired
    public CollaborationModelUploadService(
        WorkspaceAccessService workspaceAccess,
        JdbcModelUploadSessionRepository repository,
        ObjectProvider<ModelUploadTargetGateway> targets,
        ObjectProvider<ModelUploadFinalizationGateway> finalization,
        StagedUploadApplicationService stagedUploads,
        CollaborationTokenCodec tokenCodec,
        ModelUploadRequestDigest requestDigest,
        Clock clock
    ) {
        this.workspaceAccess = workspaceAccess;
        this.repository = repository;
        this.targets = targets.getIfAvailable();
        this.finalization = finalization.getIfAvailable();
        this.stagedUploads = stagedUploads;
        this.tokenCodec = tokenCodec;
        this.requestDigest = requestDigest;
        this.clock = clock;
    }

    public CollaborationBimDtos.PreparedModelUpload prepareNewModel(
        Long projectId,
        String workspaceToken,
        CollaborationBimDtos.PrepareModelUploadRequest request
    ) {
        requirePrepareDeclaration(projectId, request, true);
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_CREATE);
        targetGateway().requireNewModelTarget(projectId, request.sectionNodeId());
        return prepare(
            "NEW_MODEL",
            projectId,
            null,
            null,
            request.modelName().trim(),
            request.sectionNodeId(),
            context,
            request
        );
    }

    public CollaborationBimDtos.PreparedModelUpload prepareVersion(
        Long projectId,
        Long modelId,
        String workspaceToken,
        CollaborationBimDtos.PrepareModelUploadRequest request
    ) {
        requirePrepareDeclaration(projectId, request, false);
        if (modelId == null || modelId <= 0) {
            throw invalidDeclaration();
        }
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            BIM_UPLOAD_VERSION
        );
        ModelUploadTargetGateway.ExistingModelTarget target =
            targetGateway().requireVersionTarget(projectId, modelId);
        if (target == null
            || !projectId.equals(target.resourceProjectId())
            || !modelId.equals(target.modelId())
            || target.fileId() == null || target.fileId() <= 0
            || (target.sectionNodeId() != null && target.sectionNodeId() <= 0)
            || !hasLength(target.modelName(), 1, 255)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_TARGET_INVALID",
                "当前项目模型不可用于版本上传",
                HttpStatus.NOT_FOUND
            );
        }
        return prepare(
            "MODEL_VERSION",
            projectId,
            modelId,
            target.fileId(),
            target.modelName().trim(),
            target.sectionNodeId(),
            context,
            request
        );
    }

    public CollaborationBimDtos.ModelUpload getStatus(
        Long projectId,
        String uploadSessionId,
        String workspaceToken
    ) {
        ModelUploadSession session = requireSession(projectId, uploadSessionId);
        requireOwnedContext(session, workspaceToken);
        if (session.status() == ModelUploadSession.Status.FINALIZED) {
            ModelUploadFinalizationGateway.FinalizedUpload finalized = requireFinalizedResult(session);
            return uploadStatus(session, finalized.modelId(), finalized.revisionId());
        }
        return uploadStatus(session, session.modelId(), null);
    }

    public CollaborationBimDtos.ModelUpload uploadContent(
        Long projectId,
        String uploadSessionId,
        String workspaceToken,
        String rawUploadTicket,
        String contentType,
        long contentLength,
        InputStream content
    ) {
        ModelUploadSession session = requireSession(projectId, uploadSessionId);
        requireOwnedContext(session, workspaceToken);
        if (rawUploadTicket == null || rawUploadTicket.isBlank()
            || content == null
            || contentType == null
            || !session.declaredContentType().equals(contentType.trim().toLowerCase(Locale.ROOT))
            || contentLength != session.declaredSizeBytes()) {
            throw new BusinessException(
                "COLLAB_UPLOAD_CONTENT_MISMATCH",
                "上传内容类型或长度与 prepare 声明不一致",
                HttpStatus.BAD_REQUEST
            );
        }
        Instant now = clock.instant();
        String submittedHash = tokenCodec.sha256(rawUploadTicket.trim());
        if (!repository.consumeTicket(session, submittedHash, now)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_TICKET_INVALID",
                "上传票据无效、已过期或已使用",
                HttpStatus.UNAUTHORIZED
            );
        }
        try {
            StagedUploadApplicationService.UploadResult result = stagedUploads.upload(
                session.id(),
                content,
                now
            );
            if (!"UPLOADED".equals(result.status())
                || !Objects.equals(result.sizeBytes(), session.declaredSizeBytes())
                || (session.clientChecksum() != null
                    && !session.clientChecksum().equalsIgnoreCase(normalizeChecksum(result.checksum())))) {
                throw new BusinessException(
                    "COLLAB_UPLOAD_CONTENT_MISMATCH",
                    "暂存内容与 prepare 声明不一致",
                    HttpStatus.CONFLICT
                );
            }
            workspaceAccess.requireSessionAccess(
                session.workspaceSessionId(),
                session.userId(),
                session.projectId(),
                session.memberId(),
                session.memberAuthVersion(),
                session.requiredPermission()
            );
            return new CollaborationBimDtos.ModelUpload(
                session.id(),
                result.status(),
                session.modelId(),
                null,
                session.expiresAt()
            );
        } catch (RuntimeException failure) {
            abortAndCleanup(session, now, failure);
            throw failure;
        }
    }

    public void abort(Long projectId, String uploadSessionId, String workspaceToken) {
        ModelUploadSession session = requireSession(projectId, uploadSessionId);
        requireOwnedContext(session, workspaceToken);
        if (session.status() == ModelUploadSession.Status.FINALIZED) {
            throw new BusinessException(
                "COLLAB_UPLOAD_ALREADY_FINALIZED",
                "已完成的模型版本不能中止",
                HttpStatus.CONFLICT
            );
        }
        Instant now = clock.instant();
        if (session.status() != ModelUploadSession.Status.ABORTED
            && session.status() != ModelUploadSession.Status.EXPIRED
            && !repository.abortIfOpen(session, now)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_STATE_CHANGED",
                "上传会话状态已变化，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
        stagedUploads.cleanup(session.id(), now);
    }

    public CollaborationBimDtos.FinalizedModelUpload finalizeUpload(
        Long projectId,
        String uploadSessionId,
        String workspaceToken
    ) {
        ModelUploadSession session = requireSession(projectId, uploadSessionId);
        Instant now = clock.instant();
        requireStoredSessionAccess(session, now);
        requireOwnedContext(session, workspaceToken);
        if (session.status() != ModelUploadSession.Status.UPLOADED
            && session.status() != ModelUploadSession.Status.FINALIZED) {
            throw new BusinessException(
                "COLLAB_UPLOAD_NOT_UPLOADED",
                "上传内容尚未完成暂存",
                HttpStatus.CONFLICT
            );
        }
        if (session.status() == ModelUploadSession.Status.UPLOADED
            && !session.expiresAt().isAfter(now)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_EXPIRED",
                "上传会话已过期，请重新上传",
                HttpStatus.GONE
            );
        }
        if (session.status() == ModelUploadSession.Status.FINALIZED) {
            ModelUploadFinalizationGateway.FinalizedUpload frozen = requireFinalizedResult(session);
            return new CollaborationBimDtos.FinalizedModelUpload(
                frozen.modelId(),
                frozen.revisionId()
            );
        }

        ModelUploadFinalizationGateway.FinalizedUpload result;
        if (session.modelId() == null) {
            targetGateway().requireNewModelTarget(session.projectId(), session.sectionNodeId());
            result = finalizationGateway().finalizeNewModel(session);
        } else {
            ModelUploadTargetGateway.ExistingModelTarget target =
                targetGateway().requireVersionTarget(session.projectId(), session.modelId());
            requireSameVersionTarget(session, target);
            result = finalizationGateway().finalizeVersion(session, target);
        }
        if (!validFinalizedResult(session, result)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_FINALIZE_RESULT_INVALID",
                "共享版本服务未返回有效的模型版本标识",
                HttpStatus.CONFLICT
            );
        }
        return new CollaborationBimDtos.FinalizedModelUpload(result.modelId(), result.revisionId());
    }

    private ModelUploadTargetGateway targetGateway() {
        if (targets == null) {
            throw gatewayUnavailable();
        }
        return targets;
    }

    private ModelUploadFinalizationGateway finalizationGateway() {
        if (finalization == null) {
            throw gatewayUnavailable();
        }
        return finalization;
    }

    private ModelUploadFinalizationGateway.FinalizedUpload requireFinalizedResult(
        ModelUploadSession session
    ) {
        return finalizationGateway().findFinalized(session)
            .filter(result -> validFinalizedResult(session, result))
            .orElseThrow(CollaborationModelUploadService::finalizedResultMissing);
    }

    private boolean validFinalizedResult(
        ModelUploadSession session,
        ModelUploadFinalizationGateway.FinalizedUpload result
    ) {
        return result != null
            && Objects.equals(session.projectId(), result.resourceProjectId())
            && result.fileId() != null && result.fileId() > 0
            && result.modelId() != null && result.modelId() > 0
            && result.revisionId() != null && result.revisionId() > 0
            && result.revisionNumber() != null && result.revisionNumber() > 0
            && Objects.equals(session.id(), result.sourceUploadSessionId())
            && Objects.equals(session.requestDigest(), digestForSession(
                session,
                session.modelId() == null ? null : result.fileId()
            ))
            && (session.modelId() == null
                ? result.revisionNumber() == 1
                : session.modelId().equals(result.modelId()));
    }

    private void requireStoredSessionAccess(ModelUploadSession session, Instant now) {
        try {
            workspaceAccess.requireSessionAccess(
                session.workspaceSessionId(),
                session.userId(),
                session.projectId(),
                session.memberId(),
                session.memberAuthVersion(),
                session.requiredPermission()
            );
        } catch (RuntimeException failure) {
            abortAndCleanup(session, now, failure);
            throw failure;
        }
    }

    private void requireSameVersionTarget(
        ModelUploadSession session,
        ModelUploadTargetGateway.ExistingModelTarget target
    ) {
        if (target == null
            || !Objects.equals(session.projectId(), target.resourceProjectId())
            || !Objects.equals(session.modelId(), target.modelId())
            || target.fileId() == null || target.fileId() <= 0
            || !Objects.equals(session.modelName(), target.modelName())
            || !Objects.equals(session.sectionNodeId(), target.sectionNodeId())
            || !Objects.equals(session.requestDigest(), digestForSession(session, target.fileId()))) {
            throw new BusinessException(
                "COLLAB_UPLOAD_TARGET_CHANGED",
                "模型或工程节点已变更，请重新 prepare",
                HttpStatus.CONFLICT
            );
        }
    }

    private void abortAndCleanup(
        ModelUploadSession session,
        Instant now,
        RuntimeException originalFailure
    ) {
        if (!repository.abortIfOpen(session, now)) {
            return;
        }
        try {
            stagedUploads.cleanup(session.id(), now);
        } catch (RuntimeException cleanupFailure) {
            originalFailure.addSuppressed(cleanupFailure);
        }
    }

    private CollaborationBimDtos.PreparedModelUpload prepare(
        String operation,
        Long projectId,
        Long modelId,
        Long targetFileId,
        String modelName,
        Long sectionNodeId,
        WorkspaceAccessContext context,
        CollaborationBimDtos.PrepareModelUploadRequest request
    ) {
        Instant now = clock.instant();
        Instant expiresAt = earlier(now.plus(UPLOAD_TTL), context.expiresAt());
        String rawTicket = tokenCodec.randomToken();
        String checksum = normalizeChecksum(request.checksum());
        String digest = requestDigest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            operation, projectId, modelId, targetFileId, modelName, sectionNodeId, request.remark(),
            request.originalName(), request.contentType(), request.sizeBytes(), checksum
        ));
        Optional<ModelUploadSession> existing = repository.findByIdempotency(
            projectId,
            context.memberId(),
            request.idempotencyKey().trim()
        );
        if (existing.isPresent()) {
            return reusePrepared(
                existing.get(), digest, context, projectId, rawTicket, expiresAt, now
            );
        }
        String sessionId = UUID.randomUUID().toString();
        ModelUploadSession session = new ModelUploadSession(
            sessionId,
            projectId,
            modelId,
            context.memberId(),
            context.userId(),
            context.memberAuthVersion(),
            context.workspaceSessionId(),
            request.idempotencyKey().trim(),
            digest,
            modelName,
            sectionNodeId,
            normalizeOptional(request.remark()),
            request.originalName().trim(),
            request.contentType().trim().toLowerCase(Locale.ROOT),
            request.sizeBytes(),
            checksum,
            tokenCodec.sha256(rawTicket),
            expiresAt,
            null,
            ModelUploadSession.Status.PREPARED,
            expiresAt,
            null,
            null,
            null
        );
        try {
            repository.insert(session);
        } catch (DuplicateKeyException collision) {
            ModelUploadSession winner = repository.findByIdempotency(
                projectId,
                context.memberId(),
                session.idempotencyKey()
            ).orElseThrow(() -> collision);
            requireReusableRequest(winner, digest, context, projectId);
            throw new BusinessException(
                "COLLAB_UPLOAD_PREPARE_RACE",
                "同一上传请求正在并发处理，请使用原请求结果或稍后重试",
                HttpStatus.CONFLICT
            );
        }
        return prepared(session, rawTicket);
    }

    private CollaborationBimDtos.PreparedModelUpload reusePrepared(
        ModelUploadSession current,
        String digest,
        WorkspaceAccessContext context,
        Long projectId,
        String rawTicket,
        Instant expiresAt,
        Instant now
    ) {
        requireReusableRequest(current, digest, context, projectId);
        String replacementHash = tokenCodec.sha256(rawTicket);
        if (!repository.rotatePreparedTicket(current, replacementHash, expiresAt, now)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_NOT_PREPARED",
                "上传会话已进入下一状态，请查询上传结果",
                HttpStatus.CONFLICT
            );
        }
        return prepared(withTicket(current, replacementHash, expiresAt), rawTicket);
    }

    private static void requireReusableRequest(
        ModelUploadSession current,
        String digest,
        WorkspaceAccessContext context,
        Long projectId
    ) {
        if (!current.requestDigest().equals(digest)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_IDEMPOTENCY_CONFLICT",
                "同一幂等键已用于其他模型上传请求",
                HttpStatus.CONFLICT
            );
        }
        if (!sameContext(current, context, projectId)) {
            throw new BusinessException(
                "COLLAB_UPLOAD_IDEMPOTENCY_CONTEXT_MISMATCH",
                "该幂等键属于另一工作区会话，请使用新的幂等键",
                HttpStatus.CONFLICT
            );
        }
    }

    private static CollaborationBimDtos.PreparedModelUpload prepared(
        ModelUploadSession session,
        String rawTicket
    ) {
        List<String> allowedTypes = CollaborationProtocol.ALLOWED_MODEL_CONTENT_TYPES.stream()
            .sorted(Comparator.naturalOrder())
            .toList();
        return new CollaborationBimDtos.PreparedModelUpload(
            session.id(),
            rawTicket,
            "/api/collaboration/projects/" + session.projectId()
                + "/model-uploads/" + session.id() + "/content",
            session.expiresAt(),
            CollaborationProtocol.MAX_MODEL_UPLOAD_BYTES,
            allowedTypes
        );
    }

    private CollaborationBimDtos.ModelUpload uploadStatus(
        ModelUploadSession session,
        Long modelId,
        Long revisionId
    ) {
        return new CollaborationBimDtos.ModelUpload(
            session.id(),
            session.status().name(),
            modelId,
            revisionId,
            session.expiresAt()
        );
    }

    private ModelUploadSession requireSession(Long projectId, String uploadSessionId) {
        if (projectId == null || projectId <= 0
            || uploadSessionId == null || uploadSessionId.isBlank()) {
            throw new BusinessException(
                "COLLAB_UPLOAD_NOT_FOUND",
                "上传会话不存在或已无权访问",
                HttpStatus.NOT_FOUND
            );
        }
        return repository.findByProjectAndId(projectId, uploadSessionId.trim())
            .orElseThrow(() -> new BusinessException(
                "COLLAB_UPLOAD_NOT_FOUND",
                "上传会话不存在或已无权访问",
                HttpStatus.NOT_FOUND
            ));
    }

    private WorkspaceAccessContext requireOwnedContext(
        ModelUploadSession session,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            session.projectId(),
            workspaceToken,
            session.requiredPermission()
        );
        workspaceAccess.requireResourceProject(context, session.projectId());
        if (!sameContext(session, context, session.projectId())) {
            throw new BusinessException(
                "COLLAB_UPLOAD_NOT_FOUND",
                "上传会话不存在或已无权访问",
                HttpStatus.NOT_FOUND
            );
        }
        return context;
    }

    private static ModelUploadSession withTicket(
        ModelUploadSession session,
        String ticketHash,
        Instant expiresAt
    ) {
        return new ModelUploadSession(
            session.id(), session.projectId(), session.modelId(), session.memberId(), session.userId(),
            session.memberAuthVersion(), session.workspaceSessionId(), session.idempotencyKey(),
            session.requestDigest(), session.modelName(), session.sectionNodeId(), session.remark(),
            session.declaredName(), session.declaredContentType(), session.declaredSizeBytes(),
            session.clientChecksum(), ticketHash, expiresAt, session.stagingObjectId(), session.status(),
            expiresAt, session.uploadedAt(), session.finalizedAt(), session.abortedAt()
        );
    }

    private static boolean sameContext(
        ModelUploadSession session,
        WorkspaceAccessContext context,
        Long projectId
    ) {
        return Objects.equals(session.projectId(), projectId)
            && Objects.equals(session.projectId(), context.projectId())
            && Objects.equals(session.memberId(), context.memberId())
            && Objects.equals(session.userId(), context.userId())
            && session.memberAuthVersion() == context.memberAuthVersion()
            && Objects.equals(session.workspaceSessionId(), context.workspaceSessionId());
    }

    private static String normalizeChecksum(String value) {
        String normalized = normalizeOptional(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring(7) : normalized;
    }

    private String digestForSession(ModelUploadSession session, Long targetFileId) {
        return requestDigest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            session.modelId() == null ? "NEW_MODEL" : "MODEL_VERSION",
            session.projectId(),
            session.modelId(),
            targetFileId,
            session.modelName(),
            session.sectionNodeId(),
            session.remark(),
            session.declaredName(),
            session.declaredContentType(),
            session.declaredSizeBytes(),
            session.clientChecksum()
        ));
    }

    private static void requirePrepareDeclaration(
        Long projectId,
        CollaborationBimDtos.PrepareModelUploadRequest request,
        boolean modelNameRequired
    ) {
        if (projectId == null || projectId <= 0 || request == null
            || !hasLength(request.idempotencyKey(), 1, 128)
            || !isAscii(request.idempotencyKey().trim())
            || (modelNameRequired && !hasLength(request.modelName(), 1, 255))
            || (!modelNameRequired && (normalizeOptional(request.modelName()) != null
                || request.sectionNodeId() != null))
            || (request.sectionNodeId() != null && request.sectionNodeId() <= 0)
            || (request.remark() != null && request.remark().trim().length() > 1000)
            || !hasLength(request.originalName(), 1, 255)
            || !hasLength(request.contentType(), 1, 128)
            || !CollaborationProtocol.ALLOWED_MODEL_CONTENT_TYPES.contains(
                request.contentType().trim().toLowerCase(Locale.ROOT)
            )
            || request.sizeBytes() <= 0
            || request.sizeBytes() > CollaborationProtocol.MAX_MODEL_UPLOAD_BYTES
            || (normalizeOptional(request.checksum()) != null
                && !CollaborationProtocol.isValidChecksum(request.checksum().trim()))) {
            throw invalidDeclaration();
        }
    }

    private static BusinessException invalidDeclaration() {
        return new BusinessException(
            "COLLAB_UPLOAD_DECLARATION_INVALID",
            "上传文件声明不完整或超出允许范围",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException finalizedResultMissing() {
        return new BusinessException(
            "COLLAB_UPLOAD_FINALIZED_RESULT_MISSING",
            "已完成上传缺少不可变的模型版本结果",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException gatewayUnavailable() {
        return new BusinessException(
            "COLLAB_UPLOAD_GATEWAY_UNAVAILABLE",
            "模型上传的共享版本服务尚未就绪",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }

    private static boolean hasLength(String value, int min, int max) {
        if (value == null) {
            return false;
        }
        int length = value.trim().length();
        return length >= min && length <= max;
    }

    private static boolean isAscii(String value) {
        return value.chars().allMatch(character -> character > 0 && character <= 0x7f);
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }
}
