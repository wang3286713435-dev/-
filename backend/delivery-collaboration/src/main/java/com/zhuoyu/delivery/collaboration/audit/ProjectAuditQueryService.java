package com.zhuoyu.delivery.collaboration.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditEvent;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditEventPage;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditTarget;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditRepository.ProjectAuditRow;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectAuditQueryService {

    private static final String AUDIT_VIEW = "COLLAB_AUDIT:VIEW:PROJECT";
    private static final String PROJECT_SCOPE = "PROJECT";
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Pattern SAFE_ACTION = Pattern.compile(
        "[a-z][a-z0-9.-]{0,127}"
    );
    private static final Pattern SAFE_RESULT = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern SAFE_TARGET_TYPE = Pattern.compile(
        "[A-Z][A-Z0-9_]{0,63}"
    );
    private static final Pattern SERVER_TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();

    private final WorkspaceAccessService workspaceAccess;
    private final ProjectAuthorizationApplicationService authorization;
    private final ProjectAuditRepository repository;
    private final ProjectAuditCursorCodec cursorCodec;

    public ProjectAuditQueryService(
        WorkspaceAccessService workspaceAccess,
        ProjectAuthorizationApplicationService authorization,
        ProjectAuditRepository repository,
        ProjectAuditCursorCodec cursorCodec
    ) {
        this.workspaceAccess = workspaceAccess;
        this.authorization = authorization;
        this.repository = repository;
        this.cursorCodec = cursorCodec;
    }

    public AuditEventPage list(
        Long projectId,
        String workspaceToken,
        String cursor,
        int limit
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireProjectAccess(
            projectId,
            workspaceToken
        );
        requireAuthorizedInternalEmployee(context);
        int pageSize = normalizeLimit(limit);
        long beforeId = hasText(cursor)
            ? cursorCodec.decode(cursor, projectId, context.memberId()).beforeId()
            : Long.MAX_VALUE;
        List<ProjectAuditRow> rows = new ArrayList<>(repository.listBefore(
            projectId,
            beforeId,
            pageSize + 1
        ));
        if (rows.stream().anyMatch(row -> !Objects.equals(projectId, row.projectId()))) {
            throw resourceNotFound();
        }
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) {
            rows = rows.subList(0, pageSize);
        }
        String nextCursor = hasMore && !rows.isEmpty()
            ? cursorCodec.encode(new ProjectAuditCursorCodec.Cursor(
                projectId,
                context.memberId(),
                rows.getLast().id()
            ))
            : null;
        return new AuditEventPage(
            projectId,
            rows.stream().map(this::toEvent).toList(),
            nextCursor,
            hasMore
        );
    }

    private void requireAuthorizedInternalEmployee(WorkspaceAccessContext context) {
        if (context.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw forbidden();
        }
        try {
            authorization.requireAllowed(
                context.userId(),
                context.projectId(),
                AUDIT_VIEW,
                PROJECT_SCOPE
            );
        } catch (BusinessException exception) {
            throw forbidden();
        }
    }

    private AuditEvent toEvent(ProjectAuditRow row) {
        String actor = row.actorUserId() == null
            ? "SYSTEM"
            : opaque("act_", "actor", row.projectId(), Long.toString(row.actorUserId()));
        String targetType = safeTargetType(row.targetType());
        String targetId = opaque(
            "tgt_",
            "target:" + targetType,
            row.projectId(),
            row.targetId() == null ? "UNSPECIFIED" : row.targetId()
        );
        return new AuditEvent(
            normalizeOptional(row.traceId()),
            actor,
            safeAction(row.actionCode()),
            extractResult(row.detailsJson()),
            new AuditTarget(targetType, targetId),
            row.createdAt()
        );
    }

    private static String safeAction(String actionCode) {
        if (!hasText(actionCode)) {
            return "collaboration.unknown";
        }
        String normalized = actionCode.trim();
        return SAFE_ACTION.matcher(normalized).matches()
            ? normalized
            : "collaboration.unknown";
    }

    private static String safeTargetType(String targetType) {
        if (!hasText(targetType)) {
            return "UNKNOWN";
        }
        String normalized = targetType.trim();
        return SAFE_TARGET_TYPE.matcher(normalized).matches()
            ? normalized
            : "UNKNOWN";
    }

    private String opaque(String prefix, String purpose, Long projectId, String value) {
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(
            cursorCodec.opaqueDigest(purpose, projectId, value)
        );
    }

    private static String extractResult(String detailsJson) {
        if (!hasText(detailsJson)) {
            return "RECORDED";
        }
        try {
            JsonNode root = AUDIT_JSON.readTree(detailsJson);
            String candidate = root.path("after").path("result").asText(null);
            if (!hasText(candidate)) {
                candidate = root.path("result").asText(null);
            }
            if (!hasText(candidate)) {
                return "RECORDED";
            }
            String normalized = candidate.trim().toUpperCase(Locale.ROOT);
            return SAFE_RESULT.matcher(normalized).matches() ? normalized : "RECORDED";
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException exception) {
            return "RECORDED";
        }
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(limit, MAX_PAGE_SIZE);
    }

    private static String normalizeOptional(String value) {
        if (!hasText(value)) {
            return null;
        }
        String normalized = value.trim();
        return SERVER_TRACE_ID.matcher(normalized).matches() ? normalized : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static BusinessException forbidden() {
        return new BusinessException(
            "COLLAB_ACTION_FORBIDDEN",
            "当前项目角色无权查看协同审计",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
