package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class CollaborationFileService {

    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final SharedFileGateway gateway;

    public CollaborationFileService(WorkspaceAccessService workspaceAccess, SharedFileGateway gateway) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    public List<FileDtos.CollaborationFileSummary> listFiles(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, FILE_VIEW);
        List<SharedFileGateway.FileResource> resources = gateway.findByProjectId(projectId);
        if (resources == null || resources.isEmpty()) {
            return List.of();
        }
        resources.forEach(resource ->
            workspaceAccess.requireResourceProject(context, resource.resourceProjectId()));
        return resources.stream()
            .map(CollaborationFileService::toSummary)
            .toList();
    }

    private static FileDtos.CollaborationFileSummary toSummary(SharedFileGateway.FileResource resource) {
        return new FileDtos.CollaborationFileSummary(
            resource.fileId(),
            resource.originalName(),
            resource.fileKind(),
            resource.mimeType(),
            resource.sizeBytes(),
            resource.currentRevisionId()
        );
    }
}
