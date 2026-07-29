package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record WorkspaceSession(
    Long id,
    String webSessionId,
    Long userId,
    Long accountAuthVersion,
    String audience,
    Long projectId,
    Long memberId,
    Long memberAuthVersion,
    Instant expiresAt
) {

    public WorkspaceSession(
        Long id,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Instant expiresAt
    ) {
        this(
            id,
            null,
            userId,
            null,
            null,
            projectId,
            memberId,
            memberAuthVersion,
            expiresAt
        );
    }

    public record New(
        TokenDigest tokenDigest,
        String webSessionId,
        Long userId,
        Long accountAuthVersion,
        String audience,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Instant expiresAt
    ) {

        public New(
            TokenDigest tokenDigest,
            Long userId,
            Long projectId,
            Long memberId,
            Long memberAuthVersion,
            Instant expiresAt
        ) {
            this(
                tokenDigest,
                null,
                userId,
                null,
                null,
                projectId,
                memberId,
                memberAuthVersion,
                expiresAt
            );
        }
    }
}
