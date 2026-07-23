package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UnifiedFileQueryService {

    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final UnifiedFileQueryGateway gateway;

    public UnifiedFileQueryService(
        WorkspaceAccessService workspaceAccess,
        UnifiedFileQueryGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    public UnifiedFileDtos.BrowserPage root(
        Long projectId,
        String workspaceToken,
        int limit,
        String cursor
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            FILE_VIEW
        );
        UnifiedFileDtos.BrowserPage page = gateway.root(projectId, normalizeLimit(limit), cursor);
        validatePage(context, page);
        return page;
    }

    public UnifiedFileDtos.BrowserPage entries(
        Long projectId,
        String workspaceToken,
        String directoryId,
        int limit,
        String cursor
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            FILE_VIEW
        );
        UnifiedFileDtos.BrowserPage page = gateway.entries(
            projectId,
            directoryId,
            normalizeLimit(limit),
            cursor
        );
        validatePage(context, page);
        if (!Objects.equals(directoryId, page.directoryId())) {
            throw resourceNotFound();
        }
        return page;
    }

    public UnifiedFileDtos.BrowserPage search(
        Long projectId,
        String workspaceToken,
        String query,
        FileSearchScope scope,
        String directoryId,
        int limit,
        String cursor
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            FILE_VIEW
        );
        String normalizedQuery = query == null ? "" : query.trim();
        FileSearchScope normalizedScope = scope == null ? FileSearchScope.PROJECT : scope;
        if (normalizedQuery.isEmpty()
            || normalizedQuery.length() > 200
            || (normalizedScope != FileSearchScope.PROJECT
                && (directoryId == null || directoryId.isBlank()))) {
            throw invalidQuery();
        }
        UnifiedFileDtos.BrowserPage page = gateway.search(
            projectId,
            normalizedQuery,
            normalizedScope,
            directoryId,
            normalizeLimit(limit),
            cursor
        );
        validatePage(context, page);
        if (directoryId != null
            && !directoryId.isBlank()
            && !Objects.equals(directoryId, page.directoryId())) {
            throw resourceNotFound();
        }
        return page;
    }

    public UnifiedFileDtos.FileDetail detail(
        Long projectId,
        String workspaceToken,
        String fileId
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId,
            workspaceToken,
            FILE_VIEW
        );
        UnifiedFileDtos.FileDetail detail = gateway.detail(projectId, fileId);
        if (detail == null
            || detail.access() == null
            || detail.access().identity() == null
            || !Objects.equals(fileId, detail.access().identity().fileId())) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(
            context,
            parseProjectId(detail.access().projectId())
        );
        return detail;
    }

    private void validatePage(
        WorkspaceAccessContext context,
        UnifiedFileDtos.BrowserPage page
    ) {
        if (page == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(page.projectId()));
        if (page.items() != null) {
            page.items().forEach(item -> {
                if (item == null || item.access() == null) {
                    throw resourceNotFound();
                }
                workspaceAccess.requireResourceProject(
                    context,
                    parseProjectId(item.access().projectId())
                );
            });
        }
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return 50;
        }
        return Math.min(limit, 100);
    }

    private static Long parseProjectId(String projectId) {
        try {
            return Long.valueOf(Objects.requireNonNull(projectId));
        } catch (RuntimeException exception) {
            throw resourceNotFound();
        }
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException invalidQuery() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            "搜索条件无效，请检查关键词和搜索范围",
            HttpStatus.BAD_REQUEST
        );
    }
}
