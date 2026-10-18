package com.zhuoyu.delivery.collaboration.engineering;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnBean(EngineeringTreeGateway.class)
public class CollaborationEngineeringTreeService {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final EngineeringTreeGateway gateway;

    public CollaborationEngineeringTreeService(
        WorkspaceAccessService workspaceAccess,
        EngineeringTreeGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    public List<EngineeringTreeDtos.Node> getTree(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BIM_VIEW);
        List<EngineeringTreeGateway.Node> nodes = gateway.findByProjectId(projectId);
        if (nodes == null || nodes.isEmpty()) {
            return List.of();
        }
        nodes.forEach(node -> workspaceAccess.requireResourceProject(context, node.resourceProjectId()));

        List<EngineeringTreeGateway.Node> selectableNodes = nodes.stream()
            .filter(CollaborationEngineeringTreeService::isSelectable)
            .toList();
        Set<Long> selectableIds = selectableNodes.stream()
            .map(EngineeringTreeGateway.Node::id)
            .collect(Collectors.toCollection(HashSet::new));
        Map<Long, List<EngineeringTreeGateway.Node>> childrenByParent = selectableNodes.stream()
            .filter(node -> node.parentId() != null && selectableIds.contains(node.parentId()))
            .collect(Collectors.groupingBy(EngineeringTreeGateway.Node::parentId));

        return selectableNodes.stream()
            .filter(node -> node.parentId() == null || !selectableIds.contains(node.parentId()))
            .map(node -> toDto(node, childrenByParent, true))
            .toList();
    }

    private static boolean isSelectable(EngineeringTreeGateway.Node node) {
        return !node.deleted()
            && "ACTIVE".equalsIgnoreCase(node.status())
            && !"ROOT".equalsIgnoreCase(node.code());
    }

    private static EngineeringTreeDtos.Node toDto(
        EngineeringTreeGateway.Node node,
        Map<Long, List<EngineeringTreeGateway.Node>> childrenByParent,
        boolean responseRoot
    ) {
        return new EngineeringTreeDtos.Node(
            node.id(),
            responseRoot ? null : node.parentId(),
            node.code(),
            node.name(),
            node.pathLabel(),
            childrenByParent.getOrDefault(node.id(), List.of()).stream()
                .map(child -> toDto(child, childrenByParent, false))
                .toList()
        );
    }
}
