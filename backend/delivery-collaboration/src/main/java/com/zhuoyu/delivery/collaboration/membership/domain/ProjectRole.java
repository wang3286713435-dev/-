package com.zhuoyu.delivery.collaboration.membership.domain;

public record ProjectRole(
    Long id,
    Long projectId,
    String code,
    String name,
    String description,
    Type type,
    Status status
) {

    public static ProjectRole system(Long id, Long projectId, SystemRoleCode roleCode) {
        return new ProjectRole(
            id,
            projectId,
            roleCode.code(),
            roleCode.displayName(),
            null,
            Type.SYSTEM,
            Status.ACTIVE
        );
    }

    public enum Type {
        SYSTEM,
        CUSTOM
    }

    public enum Status {
        ACTIVE,
        DISABLED
    }
}
