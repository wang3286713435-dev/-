package com.zhuoyu.delivery.collaboration.project.domain;

import java.time.Instant;

public record ProjectSpace(
    Long id,
    Long projectId,
    Status status,
    Long initializedBy,
    Instant initializedAt
) {

    public enum Status {
        ACTIVE,
        DISABLED
    }
}
