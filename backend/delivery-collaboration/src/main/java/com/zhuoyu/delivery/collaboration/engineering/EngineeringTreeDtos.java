package com.zhuoyu.delivery.collaboration.engineering;

import java.util.List;

public final class EngineeringTreeDtos {

    private EngineeringTreeDtos() {
    }

    public record Node(
        Long id,
        Long parentId,
        String code,
        String name,
        String pathLabel,
        List<Node> children
    ) {
    }
}
