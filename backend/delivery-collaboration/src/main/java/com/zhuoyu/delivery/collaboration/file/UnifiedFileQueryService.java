package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.EnumSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UnifiedFileQueryService {

    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final UnifiedFileQueryGateway gateway;
    private final ProjectRoleRepository projectRoles;

    public UnifiedFileQueryService(
        WorkspaceAccessService workspaceAccess,
        UnifiedFileQueryGateway gateway,
        ProjectRoleRepository projectRoles
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
        this.projectRoles = projectRoles;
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
        return decoratePage(context, page);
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
        return decoratePage(context, page);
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
        return decoratePage(context, page);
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
        return detailForAuthorizedWorkspace(context, fileId);
    }

    /** For a server-held grant after the original bound session was revalidated. */
    public UnifiedFileDtos.FileDetail detailForAuthorizedWorkspace(WorkspaceAccessContext context, String fileId) {
        UnifiedFileDtos.FileDetail detail = gateway.detail(context.projectId(), fileId);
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
        return decorateDetail(context, detail);
    }

    private UnifiedFileDtos.BrowserPage decoratePage(
        WorkspaceAccessContext context,
        UnifiedFileDtos.BrowserPage page
    ) {
        var permissions = effectivePermissions(context);
        Set<FileAction> effective = effectiveFileActions(permissions);
        var selected = new LinkedHashMap<String, String>();
        if (page.items() != null && permissions.stream().anyMatch(p -> p.covers(BIM_VIEW))) {
            for (var item : page.items()) {
                var access = item.access();
                var id = access.identity();
                if ("FILE".equals(access.resourceType()) && "ACTIVE".equals(access.lifecycleState())
                    && "OBJECT_STORED".equals(access.storageState())
                    && (access.availabilityReason() == FileAvailabilityReason.AVAILABLE
                        || access.availabilityReason() == FileAvailabilityReason.UNSUPPORTED_PREVIEW)
                    && access.allowedActions() != null && access.allowedActions().contains(FileAction.VIEW)
                    && (access.contentSafety() == null || access.contentSafety().scanState() != UnifiedFileDtos.ScanState.REJECTED)
                    && "ifc".equalsIgnoreCase(item.extension()) && id != null && id.fileId() != null && id.revisionId() != null) {
                    selected.put(id.fileId(), id.revisionId());
                }
            }
        }
        Map<String,String> ready = selected.isEmpty() ? Map.of()
            : gateway.readyFileRevisions(context.projectId(), page.identityMode(), selected);
        List<UnifiedFileDtos.BrowserEntry> items = page.items() == null
            ? List.of()
            : page.items().stream().map(item -> new UnifiedFileDtos.BrowserEntry(
                decorateAccess(item.access(), effective),
                item.name(),
                item.extension(),
                item.mimeType(),
                item.sizeBytes(),
                item.revisionNumber(),
                item.modifiedAt(),
                item.hasChildren(),
                item.locationLabel(),
                item.platformAssetCode(),
                item.matchType(),
                item.matchedValue(),
                item.breadcrumbs(),
                readyMatch(item, selected, ready) ? Boolean.TRUE : null
            )).toList();
        return new UnifiedFileDtos.BrowserPage(
            page.projectId(), page.directoryId(),
            decorateAccess(page.currentDirectoryAccess(), effective),
            page.identityMode(), page.breadcrumbs(), items, page.nextCursor(),
            page.hasMore(), page.total()
        );
    }

    UnifiedFileDtos.BrowserEntry decorateInventoryEntry(WorkspaceAccessContext context, UnifiedFileDtos.BrowserEntry item) {
        return new UnifiedFileDtos.BrowserEntry(decorateAccess(item.access(), effectiveFileActions(context)),
            item.name(), item.extension(), item.mimeType(), item.sizeBytes(), item.revisionNumber(),
            item.modifiedAt(), item.hasChildren(), item.locationLabel(), item.platformAssetCode(),
            item.matchType(), item.matchedValue(), item.breadcrumbs());
    }

    private UnifiedFileDtos.FileDetail decorateDetail(
        WorkspaceAccessContext context,
        UnifiedFileDtos.FileDetail detail
    ) {
        return new UnifiedFileDtos.FileDetail(
            decorateAccess(detail.access(), effectiveFileActions(context)),
            detail.name(), detail.extension(), detail.mimeType(), detail.fileKind(),
            detail.sizeBytes(), detail.revisionNumber(), detail.versionLabel(),
            detail.disciplineCode(), detail.businessCategory(), detail.createdAt(),
            detail.modifiedAt(), detail.createdByName(), detail.modifiedByName(),
            detail.locationLabel(), detail.previewState(), detail.modelState(),
            detail.thumbnail()
        );
    }

    private static boolean readyMatch(UnifiedFileDtos.BrowserEntry item, Map<String,String> selected, Map<String,String> ready) {
        var identity = item.access().identity();
        return identity != null && identity.fileId() != null && identity.revisionId() != null
            && identity.revisionId().equals(selected.get(identity.fileId()))
            && identity.revisionId().equals(ready.get(identity.fileId()));
    }

    private List<ProjectPermission> effectivePermissions(WorkspaceAccessContext context) {
        return context.memberType() == ProjectMembership.MemberType.INTERNAL
            ? projectRoles.findEffectivePermissions(context.projectId(), context.memberId()) : List.of();
    }

    private Set<FileAction> effectiveFileActions(WorkspaceAccessContext context) {
        return effectiveFileActions(effectivePermissions(context));
    }

    private static Set<FileAction> effectiveFileActions(List<ProjectPermission> permissions) {
        EnumSet<FileAction> actions = EnumSet.of(FileAction.VIEW);
        permissions.stream()
            .filter(permission -> "FILE".equals(permission.moduleCode()))
            .map(ProjectPermission::actionCode)
            .forEach(action -> {
                try {
                    actions.add(FileAction.valueOf(action));
                } catch (IllegalArgumentException ignored) {
                    // Unknown future actions stay hidden until this contract adopts them.
                }
            });
        return actions;
    }

    private static UnifiedFileDtos.ResourceAccess decorateAccess(
        UnifiedFileDtos.ResourceAccess access,
        Set<FileAction> effective
    ) {
        EnumSet<FileAction> allowed = EnumSet.noneOf(FileAction.class);
        if (access.allowedActions() != null) {
            access.allowedActions().stream().filter(effective::contains).forEach(allowed::add);
        }
        if ("ACTIVE".equals(access.lifecycleState())) {
            if ("DIRECTORY".equals(access.resourceType())) {
                addApplicable(allowed, effective, FileAction.CREATE_DIR, FileAction.UPLOAD);
                if (access.identity() != null && access.identity().parentId() != null) {
                    addApplicable(allowed, effective,
                        FileAction.RENAME, FileAction.MOVE, FileAction.TRASH);
                }
            } else if ("FILE".equals(access.resourceType())
                && "OBJECT_STORED".equals(access.storageState())
                && (access.availabilityReason() == FileAvailabilityReason.AVAILABLE
                    || access.availabilityReason() == FileAvailabilityReason.UNSUPPORTED_PREVIEW)) {
                addApplicable(allowed, effective,
                    FileAction.UPLOAD_VERSION, FileAction.SWITCH_CURRENT,
                    FileAction.RENAME, FileAction.MOVE, FileAction.COPY, FileAction.TRASH);
            }
        }
        return new UnifiedFileDtos.ResourceAccess(
            access.projectId(), access.identity(), access.resourceType(),
            access.lifecycleState(), access.storageState(), access.availabilityReason(),
            Set.copyOf(allowed), access.rowVersion(), access.contentSafety()
        );
    }

    private static void addApplicable(
        Set<FileAction> target,
        Set<FileAction> effective,
        FileAction... candidates
    ) {
        for (FileAction candidate : candidates) {
            if (effective.contains(candidate)) {
                target.add(candidate);
            }
        }
    }

    private void validatePage(
        WorkspaceAccessContext context,
        UnifiedFileDtos.BrowserPage page
    ) {
        if (page == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(page.projectId()));
        UnifiedFileDtos.ResourceAccess currentDirectory = page.currentDirectoryAccess();
        if (currentDirectory == null
            || currentDirectory.identity() == null
            || !"DIRECTORY".equals(currentDirectory.resourceType())
            || !Objects.equals(page.directoryId(), currentDirectory.identity().directoryId())
            || currentDirectory.rowVersion() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(
            context,
            parseProjectId(currentDirectory.projectId())
        );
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
