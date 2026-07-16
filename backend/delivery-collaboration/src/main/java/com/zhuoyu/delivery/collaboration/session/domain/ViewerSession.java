package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record ViewerSession(
    Long id,
    Long workspaceSessionId,
    Long userId,
    Long projectId,
    Long memberId,
    Long memberAuthVersion,
    Long jobId,
    String lightweightName,
    TokenDigest cookieDigest,
    Instant expiresAt
) {

    public record New(
        TokenDigest handleDigest,
        TokenDigest cookieDigest,
        Long workspaceSessionId,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Long jobId,
        String lightweightName,
        Instant expiresAt
    ) {
    }
}
