package com.zhuoyu.delivery.collaboration.membership.domain;

import java.time.Instant;

public record ProjectMembership(
    Long id,
    Long projectId,
    Long userId,
    Long unitId,
    MemberType memberType,
    Status status,
    long authVersion,
    Long invitedBy,
    Instant joinedAt
) {

    public static ProjectMembership activeInternal(Long id, Long projectId, Long userId, Long invitedBy) {
        return new ProjectMembership(
            id,
            projectId,
            userId,
            null,
            MemberType.INTERNAL,
            Status.ACTIVE,
            1L,
            invitedBy,
            null
        );
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public enum MemberType {
        INTERNAL,
        EXTERNAL
    }

    public enum Status {
        ACTIVE,
        DISABLED
    }
}
