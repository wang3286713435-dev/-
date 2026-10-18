package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileUnifiedFileQueryService {

    private final MobileUnifiedFileAccessGuard accessGuard;
    private final UnifiedFileQueryGateway gateway;

    public MobileUnifiedFileQueryService(
        MobileUnifiedFileAccessGuard accessGuard,
        UnifiedFileQueryGateway gateway
    ) {
        this.accessGuard = accessGuard;
        this.gateway = gateway;
    }

    public UnifiedFileDtos.BrowserPage root(
        CurrentMobileSession current,
        Long projectId,
        int limit,
        String cursor
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.VIEW);
        UnifiedFileDtos.BrowserPage page = gateway.root(projectId, normalizeLimit(limit), cursor);
        validatePage(context, page);
        return page;
    }

    public UnifiedFileDtos.BrowserPage entries(
        CurrentMobileSession current,
        Long projectId,
        String directoryId,
        int limit,
        String cursor
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.VIEW);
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
        CurrentMobileSession current,
        Long projectId,
        String query,
        FileSearchScope scope,
        String directoryId,
        int limit,
        String cursor
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.VIEW);
        String normalizedQuery = query == null ? "" : query.trim();
        FileSearchScope normalizedScope = scope == null ? FileSearchScope.PROJECT : scope;
        String effectiveDirectoryId = normalizedScope == FileSearchScope.PROJECT
            ? null
            : directoryId;
        if (normalizedQuery.isEmpty()
            || normalizedQuery.length() > 200
            || (normalizedScope != FileSearchScope.PROJECT
                && (effectiveDirectoryId == null || effectiveDirectoryId.isBlank()))) {
            throw invalidQuery();
        }
        UnifiedFileDtos.BrowserPage page = gateway.search(
            projectId,
            normalizedQuery,
            normalizedScope,
            effectiveDirectoryId,
            normalizeLimit(limit),
            cursor
        );
        validatePage(context, page);
        if (effectiveDirectoryId != null
            && !effectiveDirectoryId.isBlank()
            && !Objects.equals(effectiveDirectoryId, page.directoryId())) {
            throw resourceNotFound();
        }
        return page;
    }

    public UnifiedFileDtos.FileDetail detail(
        CurrentMobileSession current,
        Long projectId,
        String fileId
    ) {
        MobileUnifiedFileAccessGuard.AccessContext context =
            accessGuard.require(current, projectId, FileAction.VIEW);
        UnifiedFileDtos.FileDetail detail = gateway.detail(projectId, fileId);
        if (detail == null
            || detail.access() == null
            || detail.access().identity() == null
            || !Objects.equals(fileId, detail.access().identity().fileId())
            || !Objects.equals(context.projectId().toString(), detail.access().projectId())) {
            throw resourceNotFound();
        }
        return detail;
    }

    private static void validatePage(
        MobileUnifiedFileAccessGuard.AccessContext context,
        UnifiedFileDtos.BrowserPage page
    ) {
        if (page == null || !Objects.equals(context.projectId().toString(), page.projectId())) {
            throw resourceNotFound();
        }
        UnifiedFileDtos.ResourceAccess currentDirectory = page.currentDirectoryAccess();
        if (currentDirectory == null
            || currentDirectory.identity() == null
            || !"DIRECTORY".equals(currentDirectory.resourceType())
            || currentDirectory.rowVersion() == null
            || !Objects.equals(context.projectId().toString(), currentDirectory.projectId())
            || !Objects.equals(page.directoryId(), currentDirectory.identity().directoryId())) {
            throw resourceNotFound();
        }
        if (page.items() != null) {
            page.items().forEach(item -> {
                if (item == null
                    || item.access() == null
                    || !Objects.equals(context.projectId().toString(), item.access().projectId())) {
                    throw resourceNotFound();
                }
            });
        }
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return 50;
        }
        return Math.min(limit, 100);
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND",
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
