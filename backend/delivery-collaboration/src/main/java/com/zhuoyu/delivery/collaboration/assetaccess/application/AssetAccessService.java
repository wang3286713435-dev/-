package com.zhuoyu.delivery.collaboration.assetaccess.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.io.IOException;
import java.util.Set;
import java.util.Objects;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetAccessService {

    private static final Duration ACCESS_TTL = Duration.ofMinutes(5);
    private static final ProjectPermission FILE_PREVIEW =
        new ProjectPermission("FILE", "PREVIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_DOWNLOAD =
        new ProjectPermission("FILE", "DOWNLOAD", DataScope.PROJECT);
    private static final ProjectPermission BIM_DOWNLOAD =
        new ProjectPermission("BIM", "DOWNLOAD", DataScope.PROJECT);
    private static final Set<String> SAFE_INLINE_TYPES = Set.of(
        "application/pdf",
        "image/avif",
        "image/bmp",
        "image/gif",
        "image/jpeg",
        "image/png",
        "image/webp",
        "text/plain"
    );

    private final WorkspaceAccessService workspaceAccess;
    private final JdbcAssetAccessSessionRepository sessions;
    private final AssetContentGateway contentGateway;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;
    private final ProjectAuditService audit;

    public AssetAccessService(
        WorkspaceAccessService workspaceAccess,
        JdbcAssetAccessSessionRepository sessions,
        AssetContentGateway contentGateway,
        CollaborationTokenCodec tokenCodec,
        Clock clock,
        ProjectAuditService audit
    ) {
        this.workspaceAccess = workspaceAccess;
        this.sessions = sessions;
        this.contentGateway = contentGateway;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public IssuedTicket issueCurrent(
        Long projectId,
        Long fileId,
        AssetAccessSession.Action action,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = requireWorkspace(projectId, workspaceToken, action);
        AssetAccessSession.Target target = contentGateway.resolveCurrent(projectId, fileId);
        return issue(context, fileId, action, target);
    }

    @Transactional
    public IssuedTicket issueRevision(
        Long projectId,
        Long fileId,
        Long revisionId,
        AssetAccessSession.Action action,
        String workspaceToken
    ) {
        WorkspaceAccessContext context = requireWorkspace(projectId, workspaceToken, action);
        AssetAccessSession.Target target = contentGateway.resolveRevision(projectId, fileId, revisionId);
        return issue(context, fileId, action, target);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthorizedContent open(String rawHandle) {
        if (rawHandle == null || rawHandle.isBlank()) {
            throw invalidHandle();
        }
        Instant now = clock.instant();
        AssetAccessSession session = sessions
            .findActive(new TokenDigest(tokenCodec.sha256(rawHandle)), now)
            .orElseThrow(AssetAccessService::invalidHandle);
        ProjectPermission requiredPermission = permissionFor(session.action());
        WorkspaceAccessContext context = workspaceAccess.requireSessionAccess(
            session.workspaceSessionId(),
            session.userId(),
            session.projectId(),
            session.memberId(),
            session.memberAuthVersion(),
            requiredPermission
        );
        workspaceAccess.requireResourceProject(context, session.target().projectId());
        if (session.action() == AssetAccessSession.Action.DOWNLOAD
            && contentGateway.isModelAsset(session.target())) {
            workspaceAccess.requireSessionAccess(
                session.workspaceSessionId(),
                session.userId(),
                session.projectId(),
                session.memberId(),
                session.memberAuthVersion(),
                BIM_DOWNLOAD
            );
        }
        AssetContentGateway.OpenedContent opened;
        try {
            opened = contentGateway.open(session.target());
        } catch (BusinessException exception) {
            sessions.revokeById(session.id(), now);
            throw exception;
        }
        MediaType mediaType;
        try {
            workspaceAccess.requireResourceProject(context, opened.resourceProjectId());
            if (!Objects.equals(opened.fileId(), session.target().fileId())
                || opened.resource() == null
                || opened.contentLength() == null
                || opened.contentLength() < 0
                || opened.contentType() == null
                || opened.contentType().isBlank()
                || opened.fileName() == null
                || opened.fileName().isBlank()) {
                throw resourceNotFound();
            }
            mediaType = MediaType.parseMediaType(opened.contentType());
        } catch (RuntimeException exception) {
            closeQuietly(opened == null ? null : opened.resource());
            sessions.revokeById(session.id(), now);
            if (exception instanceof BusinessException businessException) {
                throw businessException;
            }
            throw resourceNotFound();
        }
        boolean safeMediaType = isSafeInline(mediaType);
        boolean safeInline = session.action() == AssetAccessSession.Action.PREVIEW && safeMediaType;
        String responseContentType = safeMediaType
            ? mediaType.toString()
            : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        try {
            audit.record(
                session.projectId(),
                session.userId(),
                ProjectAuditService.Action.ASSET_ACCESS_OPEN,
                ProjectAuditService.Target.FILE_RESOURCE,
                session.target().fileId()
            );
        } catch (RuntimeException exception) {
            closeQuietly(opened.resource());
            throw exception;
        }
        return new AuthorizedContent(
            opened.resource(),
            responseContentType,
            opened.contentLength(),
            opened.fileName(),
            safeInline ? "inline" : "attachment"
        );
    }

    private static boolean isSafeInline(MediaType mediaType) {
        String type = mediaType.getType().toLowerCase(java.util.Locale.ROOT);
        String subtype = mediaType.getSubtype().toLowerCase(java.util.Locale.ROOT);
        return SAFE_INLINE_TYPES.contains(type + "/" + subtype)
            || "audio".equals(type)
            || "video".equals(type);
    }

    private static void closeQuietly(Resource resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.getInputStream().close();
        } catch (IOException ignored) {
            // The authorization failure remains the useful client-facing result.
        }
    }

    private WorkspaceAccessContext requireWorkspace(
        Long projectId,
        String workspaceToken,
        AssetAccessSession.Action action
    ) {
        if (action == null) {
            throw new BusinessException(
                "COLLAB_ASSET_ACTION_REQUIRED",
                "文件访问动作不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        return workspaceAccess.requireAccess(projectId, workspaceToken, permissionFor(action));
    }

    private IssuedTicket issue(
        WorkspaceAccessContext context,
        Long requestedFileId,
        AssetAccessSession.Action action,
        AssetAccessSession.Target target
    ) {
        if (target == null || !Objects.equals(target.fileId(), requestedFileId)) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, target.projectId());
        requireModelDownloadPermission(context, action, target);
        contentGateway.verifyReadable(target);
        Instant now = clock.instant();
        Instant expiresAt = earlier(now.plus(ACCESS_TTL), context.expiresAt());
        if (!expiresAt.isAfter(now)) {
            throw new BusinessException(
                "COLLAB_SESSION_EXPIRED",
                "工作区会话已过期，请重新进入项目",
                HttpStatus.UNAUTHORIZED
            );
        }
        String handle = tokenCodec.randomToken();
        sessions.insert(new AssetAccessSession.New(
            new TokenDigest(tokenCodec.sha256(handle)),
            context.workspaceSessionId(),
            context.userId(),
            context.projectId(),
            context.memberId(),
            context.memberAuthVersion(),
            action,
            target,
            expiresAt
        ));
        audit.record(
            context.projectId(),
            context.userId(),
            ProjectAuditService.Action.ASSET_ACCESS_SESSION_CREATE,
            ProjectAuditService.Target.FILE_RESOURCE,
            requestedFileId
        );
        return new IssuedTicket(handle, expiresAt);
    }

    private void requireModelDownloadPermission(
        WorkspaceAccessContext context,
        AssetAccessSession.Action action,
        AssetAccessSession.Target target
    ) {
        if (action != AssetAccessSession.Action.DOWNLOAD || !contentGateway.isModelAsset(target)) {
            return;
        }
        workspaceAccess.requireSessionAccess(
            context.workspaceSessionId(),
            context.userId(),
            context.projectId(),
            context.memberId(),
            context.memberAuthVersion(),
            BIM_DOWNLOAD
        );
    }

    private static ProjectPermission permissionFor(AssetAccessSession.Action action) {
        return action == AssetAccessSession.Action.PREVIEW ? FILE_PREVIEW : FILE_DOWNLOAD;
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private static BusinessException invalidHandle() {
        return new BusinessException(
            "COLLAB_ASSET_ACCESS_INVALID",
            "文件访问凭证不存在或已过期",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    public record IssuedTicket(String handle, Instant expiresAt) {
    }

    public record AuthorizedContent(
        Resource resource,
        String contentType,
        Long contentLength,
        String fileName,
        String dispositionType
    ) {
    }
}
