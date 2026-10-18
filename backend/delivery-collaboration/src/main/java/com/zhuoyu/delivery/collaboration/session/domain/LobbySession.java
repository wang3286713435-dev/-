package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record LobbySession(
    Long id,
    Long userId,
    String webSessionId,
    Long accountAuthVersion,
    String audience,
    Instant expiresAt,
    Instant lastSeenAt
) {

    public static final String COLLAB_AUDIENCE = "COLLAB";

    public LobbySession(Long id, Long userId, Instant expiresAt, Instant lastSeenAt) {
        this(id, userId, null, null, null, expiresAt, lastSeenAt);
    }

    public record New(
        TokenDigest tokenDigest,
        Long userId,
        String webSessionId,
        Long accountAuthVersion,
        Instant expiresAt
    ) {
        public New(TokenDigest tokenDigest, Long userId, Instant expiresAt) {
            this(tokenDigest, userId, null, null, expiresAt);
        }
    }
}
