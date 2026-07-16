package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record WorkspaceSession(
    Long id,
    Long userId,
    Long projectId,
    Long memberId,
    Long memberAuthVersion,
    Instant expiresAt
) {

    public record New(
        TokenDigest tokenDigest,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Instant expiresAt
    ) {
    }
}
