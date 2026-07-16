package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record LaunchTicket(
    Long id,
    Long userId,
    Long projectId,
    String target,
    String targetPath,
    Long jobId,
    Instant expiresAt,
    Instant consumedAt
) {

    public record New(
        TokenDigest tokenDigest,
        Long userId,
        Long projectId,
        String target,
        String targetPath,
        Long jobId,
        Instant expiresAt
    ) {
    }
}
