package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.engineering.EngineeringTreeGateway;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class MasterDataEngineeringTreeGateway implements EngineeringTreeGateway {

    private final SectionNodeRepository sectionNodes;

    public MasterDataEngineeringTreeGateway(SectionNodeRepository sectionNodes) {
        this.sectionNodes = sectionNodes;
    }

    @Override
    public List<Node> findByProjectId(Long projectId) {
        List<SectionNode> nodes = sectionNodes.findByProject(projectId);
        Map<Long, SectionNode> nodesById = nodes.stream()
            .collect(Collectors.toMap(SectionNode::id, Function.identity()));
        return nodes.stream()
            .map(node -> new Node(
                node.id(),
                node.parentId(),
                node.projectId(),
                node.code(),
                node.name(),
                pathLabel(node, nodesById),
                node.status(),
                false
            ))
            .toList();
    }

    private static String pathLabel(SectionNode node, Map<Long, SectionNode> nodesById) {
        ArrayDeque<String> names = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        SectionNode cursor = node;
        while (cursor != null && visited.add(cursor.id())) {
            if (!"ROOT".equalsIgnoreCase(cursor.code())) {
                names.addFirst(cursor.name());
            }
            cursor = cursor.parentId() == null ? null : nodesById.get(cursor.parentId());
        }
        if (names.isEmpty()) {
            return node.name();
        }
        return String.join(" / ", new ArrayList<>(names));
    }
}
