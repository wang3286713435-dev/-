package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetContentGateway;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileUnifiedFileAccessService {

    static final String CONTENT_PATH_PREFIX = "/api/mobile/v1/file-content/";
    private static final Duration TICKET_TTL = Duration.ofMinutes(5);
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

    private final MobileUnifiedFileAccessGuard accessGuard;
    private final UnifiedFileQueryGateway queryGateway;
    private final UnifiedFileAccessTargetGateway targetGateway;
    private final AssetContentGateway contentGateway;
    private final RevisionObjectBindingService revisionBindings;
    private final RevisionObjectRepository objectVersions;
    private final FileAccessTicketRepository tickets;
    private final MobileTokenCodec tokenCodec;
    private final Clock clock;
    private final AuditLogApplicationService audit;

    public MobileUnifiedFileAccessService(
        MobileUnifiedFileAccessGuard accessGuard,
        UnifiedFileQueryGateway queryGateway,
        UnifiedFileAccessTargetGateway targetGateway,
        AssetContentGateway contentGateway,
        RevisionObjectBindingService revisionBindings,
        RevisionObjectRepository objectVersions,
        FileAccessTicketRepository tickets,
        MobileTokenCodec tokenCodec,
        Clock clock,
        AuditLogApplicationService audit
    ) {
        this.accessGuard = accessGuard;
        this.queryGateway = queryGateway;
        this.targetGateway = targetGateway;
        this.contentGateway = contentGateway;
        this.revisionBindings = revisionBindings;
        this.objectVersions = objectVersions;
        this.tickets = tickets;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public UnifiedFileDtos.FileAccessTicket issueCurrent(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        FileAction action
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, action);
        UnifiedFileDtos.FileDetail detail = requireAccessibleDetail(projectId, fileId, action);
        UnifiedFileAccessTargetGateway.ResolvedTarget opaqueTarget =
            targetGateway.resolveCurrent(projectId, fileId);
        return issue(context, current, detail, opaqueTarget, action);
    }

    @Transactional
    public UnifiedFileDtos.FileAccessTicket issueRevision(
        CurrentMobileSession current,
        Long projectId,
        String fileId,
        String revisionId,
        FileAction action
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, action);
        UnifiedFileDtos.FileDetail detail = requireAccessibleDetail(projectId, fileId, action);
        UnifiedFileAccessTargetGateway.ResolvedTarget opaqueTarget =
            targetGateway.resolveRevision(projectId, fileId, revisionId);
        if (!Objects.equals(revisionId, opaqueTarget == null ? null : opaqueTarget.revisionId())
            || opaqueTarget.internalRevisionId() == null) {
            throw targetChanged();
        }
        return issue(context, current, detail, opaqueTarget, action);
    }

    private UnifiedFileDtos.FileAccessTicket issue(
        MobileUnifiedFileAccessGuard.AccessContext context,
        CurrentMobileSession current,
        UnifiedFileDtos.FileDetail detail,
        UnifiedFileAccessTargetGateway.ResolvedTarget opaqueTarget,
        FileAction action
    ) {
        requireTarget(context.projectId(), detail.access().identity().fileId(), opaqueTarget);
        AssetAccessSession.Target contentTarget;
        Long sourceObjectVersionId;
        if (opaqueTarget.internalRevisionId() != null) {
            contentTarget = contentGateway.resolveRevision(
                context.projectId(),
                opaqueTarget.internalFileId(),
                opaqueTarget.internalRevisionId()
            );
            RevisionObjectBindingService.ResolvedRevisionObject resolved =
                revisionBindings.resolveCurrent(
                    context.projectId(),
                    opaqueTarget.internalFileId(),
                    opaqueTarget.internalRevisionId()
                );
            sourceObjectVersionId = resolved.objectVersionId();
        } else {
            contentTarget = contentGateway.resolveCurrent(
                context.projectId(),
                opaqueTarget.internalFileId()
            );
            if (!(contentTarget instanceof AssetAccessSession.LegacyTarget legacyTarget)) {
                throw targetChanged();
            }
            sourceObjectVersionId = legacyTarget.objectVersionId();
        }
        requireContentTarget(opaqueTarget, contentTarget);
        requireReadableObject(opaqueTarget.internalFileId(), sourceObjectVersionId, contentTarget);
        contentGateway.verifyReadable(contentTarget);

        Instant expiresAt = clock.instant().plus(TICKET_TTL);
        String rawTicket = tokenCodec.issue();
        tickets.insertMobile(
            tokenCodec.digest(rawTicket),
            opaqueTarget.internalFileId(),
            context.projectId(),
            context.userId(),
            action.name(),
            sessionBinding(current, context),
            sourceObjectVersionId,
            expiresAt
        );
        audit.record(
            context.projectId(),
            "mobile",
            "mobile.file.access.ticket.create",
            "FILE_RESOURCE",
            String.valueOf(opaqueTarget.internalFileId()),
            context.userId(),
            Map.of("action", action.name())
        );
        return new UnifiedFileDtos.FileAccessTicket(
            context.projectId().toString(),
            opaqueTarget.fileId(),
            opaqueTarget.revisionId(),
            action,
            CONTENT_PATH_PREFIX + rawTicket,
            expiresAt.toString(),
            true
        );
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthorizedContent open(CurrentMobileSession current, String rawTicket) {
        if (rawTicket == null || rawTicket.isBlank()) {
            throw invalidTicket();
        }
        Instant now = clock.instant();
        FileAccessTicketRepository.MobileAccessTicketRow ticket = tickets
            .findMobileByTicketDigest(tokenCodec.digest(rawTicket))
            .orElseThrow(MobileUnifiedFileAccessService::invalidTicket);
        if (!"ACTIVE".equals(ticket.status())
            || !"MOBILE_MINIO_ONLY".equals(ticket.readPolicy())
            || ticket.expiresAt() == null
            || !ticket.expiresAt().isAfter(now)
            || ticket.sourceObjectVersionId() == null) {
            if (ticket.id() != null && ticket.expiresAt() != null && !ticket.expiresAt().isAfter(now)) {
                tickets.markExpired(ticket.id());
            }
            throw invalidTicket();
        }
        FileAction action = accessAction(ticket.action());
        SessionBinding issuedBinding = SessionBinding.parse(ticket.sessionBinding());
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, ticket.projectId(), action);
        requireCurrentBinding(current, context, ticket, issuedBinding);

        RevisionObjectRepository.ObjectVersionRecord object = objectVersions
            .findObjectVersion(ticket.fileId(), ticket.sourceObjectVersionId())
            .orElseThrow(MobileUnifiedFileAccessService::targetChanged);
        AssetAccessSession.Target target = frozenTarget(ticket, object);
        if (object.deleted()
            || !"OBJECT_STORED".equalsIgnoreCase(object.storageState())
            || (target instanceof AssetAccessSession.LegacyTarget && !object.active())
            || object.checksum() == null
            || object.checksum().isBlank()) {
            throw targetChanged();
        }
        AssetContentGateway.OpenedContent opened = contentGateway.open(target);
        MediaType mediaType;
        try {
            if (opened == null
                || !Objects.equals(opened.resourceProjectId(), ticket.projectId())
                || !Objects.equals(opened.fileId(), ticket.fileId())
                || opened.resource() == null
                || opened.contentLength() == null
                || opened.contentLength() < 0
                || opened.contentType() == null
                || opened.contentType().isBlank()
                || opened.fileName() == null
                || opened.fileName().isBlank()) {
                throw targetChanged();
            }
            mediaType = MediaType.parseMediaType(opened.contentType());
        } catch (RuntimeException exception) {
            closeQuietly(opened == null ? null : opened.resource());
            if (exception instanceof BusinessException businessException) {
                throw businessException;
            }
            throw targetChanged();
        }

        boolean safeMediaType = isSafeInline(mediaType);
        boolean safeInline = action == FileAction.PREVIEW && safeMediaType;
        String responseContentType = safeMediaType
            ? mediaType.toString()
            : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        try {
            audit.record(
                context.projectId(),
                "mobile",
                "mobile.file.access.open",
                "FILE_RESOURCE",
                String.valueOf(ticket.fileId()),
                context.userId(),
                Map.of("action", action.name())
            );
            tickets.markUsed(ticket.id());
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

    private AssetAccessSession.Target frozenTarget(
        FileAccessTicketRepository.MobileAccessTicketRow ticket,
        RevisionObjectRepository.ObjectVersionRecord object
    ) {
        RevisionObjectRepository.BindingRecord binding =
            objectVersions.findByObjectVersion(ticket.sourceObjectVersionId()).orElse(null);
        if (binding == null) {
            return new AssetAccessSession.LegacyTarget(
                ticket.projectId(),
                ticket.fileId(),
                ticket.sourceObjectVersionId(),
                object.checksum()
            );
        }
        if (!Objects.equals(binding.projectId(), ticket.projectId())
            || !Objects.equals(binding.fileId(), ticket.fileId())
            || !Objects.equals(binding.objectVersionId(), ticket.sourceObjectVersionId())
            || !binding.currentRead()
            || binding.retiredAt() != null) {
            throw targetChanged();
        }
        return new AssetAccessSession.RevisionTarget(
            ticket.projectId(),
            ticket.fileId(),
            binding.revisionId(),
            object.checksum()
        );
    }

    private static void requireCurrentBinding(
        CurrentMobileSession current,
        MobileUnifiedFileAccessGuard.AccessContext context,
        FileAccessTicketRepository.MobileAccessTicketRow ticket,
        SessionBinding issuedBinding
    ) {
        if (current == null
            || current.session() == null
            || !Objects.equals(current.session().sessionId(), issuedBinding.sessionId())
            || !Objects.equals(context.userId(), ticket.userId())
            || !Objects.equals(context.projectId(), ticket.projectId())
            || !Objects.equals(context.memberId(), issuedBinding.memberId())
            || context.memberAuthVersion() != issuedBinding.memberAuthVersion()) {
            throw resourceNotFound();
        }
    }

    private static FileAction accessAction(String value) {
        try {
            FileAction action = FileAction.valueOf(value);
            if (action == FileAction.PREVIEW || action == FileAction.DOWNLOAD) {
                return action;
            }
        } catch (RuntimeException ignored) {
            // Invalid persisted access records fail closed below.
        }
        throw invalidTicket();
    }

    private static boolean isSafeInline(MediaType mediaType) {
        String type = mediaType.getType().toLowerCase(Locale.ROOT);
        String subtype = mediaType.getSubtype().toLowerCase(Locale.ROOT);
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
            // The authorization or target mismatch remains the useful result.
        }
    }

    private UnifiedFileDtos.FileDetail requireAccessibleDetail(
        Long projectId,
        String fileId,
        FileAction action
    ) {
        if (action != FileAction.PREVIEW && action != FileAction.DOWNLOAD) {
            throw invalidContext();
        }
        UnifiedFileDtos.FileDetail detail = queryGateway.detail(projectId, fileId);
        if (detail == null
            || detail.access() == null
            || detail.access().identity() == null
            || !Objects.equals(projectId.toString(), detail.access().projectId())
            || !Objects.equals(fileId, detail.access().identity().fileId())
            || !"FILE".equals(detail.access().resourceType())
            || !"ACTIVE".equals(detail.access().lifecycleState())) {
            throw resourceNotFound();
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

    private void requireReadableObject(
        Long fileId,
        Long sourceObjectVersionId,
        AssetAccessSession.Target target
    ) {
        RevisionObjectRepository.ObjectVersionRecord object = objectVersions
            .findObjectVersion(fileId, sourceObjectVersionId)
            .orElseThrow(MobileUnifiedFileAccessService::targetChanged);
        if (object.deleted()
            || !"OBJECT_STORED".equalsIgnoreCase(object.storageState())
            || (target instanceof AssetAccessSession.LegacyTarget && !object.active())
            || !sameChecksum(object.checksum(), target.checksum())) {
            throw targetChanged();
        }
    }

    private static void requireTarget(
        Long projectId,
        String fileId,
        UnifiedFileAccessTargetGateway.ResolvedTarget target
    ) {
        if (target == null
            || !Objects.equals(projectId, target.projectId())
            || !Objects.equals(fileId, target.fileId())
            || target.internalFileId() == null
            || target.internalFileId() <= 0) {
            throw targetChanged();
        }
    }

    private static void requireContentTarget(
        UnifiedFileAccessTargetGateway.ResolvedTarget opaqueTarget,
        AssetAccessSession.Target contentTarget
    ) {
        if (contentTarget == null
            || !Objects.equals(opaqueTarget.projectId(), contentTarget.projectId())
            || !Objects.equals(opaqueTarget.internalFileId(), contentTarget.fileId())) {
            throw targetChanged();
        }
        if (opaqueTarget.internalRevisionId() != null
            && (!(contentTarget instanceof AssetAccessSession.RevisionTarget revisionTarget)
                || !Objects.equals(opaqueTarget.internalRevisionId(), revisionTarget.revisionId()))) {
            throw targetChanged();
        }
    }

    private static String sessionBinding(
        CurrentMobileSession current,
        MobileUnifiedFileAccessGuard.AccessContext context
    ) {
        if (current == null
            || current.session() == null
            || current.session().sessionId() == null
            || current.session().sessionId() <= 0) {
            throw invalidContext();
        }
        Long memberId = context.memberId();
        long memberAuthVersion = context.memberAuthVersion();
        if ((memberId == null && memberAuthVersion != 0)
            || (memberId != null && (memberId <= 0 || memberAuthVersion <= 0))) {
            throw invalidContext();
        }
        return "m:" + current.session().sessionId()
            + ":" + (memberId == null ? "" : memberId)
            + ":" + memberAuthVersion;
    }

    private static boolean sameChecksum(String left, String right) {
        return left != null
            && right != null
            && normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String normalizeChecksum(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:")
            ? normalized.substring("sha256:".length())
            : normalized;
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            "文件访问上下文无效，请刷新后重试",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException targetChanged() {
        return new BusinessException(
            "FILE_ACCESS_TARGET_CHANGED",
            "文件或版本状态已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException invalidTicket() {
        return new BusinessException(
            "MOBILE_FILE_ACCESS_INVALID",
            "文件访问凭证不存在或已过期",
            HttpStatus.NOT_FOUND
        );
    }

    public record AuthorizedContent(
        Resource resource,
        String contentType,
        Long contentLength,
        String fileName,
        String dispositionType
    ) {
    }

    private record SessionBinding(Long sessionId, Long memberId, long memberAuthVersion) {
        static SessionBinding parse(String value) {
            if (value == null || value.isBlank()) {
                throw invalidTicket();
            }
            String[] parts = value.split(":", -1);
            if (parts.length != 4 || !"m".equals(parts[0])) {
                throw invalidTicket();
            }
            try {
                Long sessionId = Long.valueOf(parts[1]);
                long memberAuthVersion = Long.parseLong(parts[3]);
                if (sessionId <= 0) {
                    throw invalidTicket();
                }
                if (parts[2].isBlank()) {
                    if (memberAuthVersion != 0) {
                        throw invalidTicket();
                    }
                    return new SessionBinding(sessionId, null, 0L);
                }
                Long memberId = Long.valueOf(parts[2]);
                if (memberId <= 0 || memberAuthVersion <= 0) {
                    throw invalidTicket();
                }
                return new SessionBinding(sessionId, memberId, memberAuthVersion);
            } catch (NumberFormatException exception) {
                throw invalidTicket();
            }
        }
    }
}
