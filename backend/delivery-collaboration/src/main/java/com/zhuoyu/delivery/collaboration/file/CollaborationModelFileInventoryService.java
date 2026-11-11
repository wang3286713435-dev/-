package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.workspace.ModelFileInventoryDtos.*;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class CollaborationModelFileInventoryService {
    private static final ProjectPermission VIEW = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private final WorkspaceAccessService workspaces;
    private final ModelFileInventoryGateway gateway;
    private final UnifiedFileQueryService files;

    public CollaborationModelFileInventoryService(WorkspaceAccessService workspaces, ModelFileInventoryGateway gateway,
        UnifiedFileQueryService files) {
        this.workspaces = workspaces;
        this.gateway = gateway;
        this.files = files;
    }

    public ModelFileInventoryPage read(Long projectId, String token, String cursor, int limit, String query, String format) {
        var actor = workspaces.requireAccess(projectId, token, VIEW);
        var fileActor = workspaces.requireAccess(projectId, token, FILE_VIEW);
        var result = gateway.read(actor.userId(), projectId, cursor, limit, query == null ? "" : query.strip(),
            format == null ? "" : format.strip().toUpperCase(Locale.ROOT), Set.of(ModelPreviewAction.VIEW_MODEL,
                ModelPreviewAction.SUBMIT_LIGHTWEIGHT, ModelPreviewAction.RETRY_LIGHTWEIGHT));
        workspaces.requireResourceProject(actor, Long.parseLong(result.projectId()));
        var items = result.items().stream().map(item -> {
            workspaces.requireResourceProject(actor, Long.parseLong(item.file().access().projectId()));
            return new ModelFileInventoryItem(files.decorateInventoryEntry(fileActor, item.file()), item.sourceFormat(),
                item.conversionSupported(), item.state(), item.conversion());
        }).toList();
        workspaces.requireAccess(projectId, token, VIEW);
        return new ModelFileInventoryPage(result.projectId(), result.summary(), items, result.nextCursor(), result.hasMore());
    }
}
