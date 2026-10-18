package com.zhuoyu.delivery.collaboration.engineering;

import java.util.List;

public interface EngineeringTreeGateway {

    List<Node> findByProjectId(Long projectId);

    record Node(
        Long id,
        Long parentId,
        Long resourceProjectId,
        String code,
        String name,
        String pathLabel,
        String status,
        boolean deleted
    ) {
    }
}
