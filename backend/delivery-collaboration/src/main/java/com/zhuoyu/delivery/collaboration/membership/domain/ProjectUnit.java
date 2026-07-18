package com.zhuoyu.delivery.collaboration.membership.domain;

public record ProjectUnit(
    Long id,
    Long projectId,
    String code,
    String name,
    Type type,
    Status status
) {

    public enum Type {
        OWNER,
        CONSULTING,
        DESIGN,
        SUPERVISION,
        CONSTRUCTION,
        OTHER
    }

    public enum Status {
        ACTIVE,
        DISABLED
    }
}
