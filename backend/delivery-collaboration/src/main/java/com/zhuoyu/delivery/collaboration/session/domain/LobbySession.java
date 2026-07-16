package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record LobbySession(
    Long id,
    Long userId,
    Instant expiresAt,
    Instant lastSeenAt
) {

    public record New(TokenDigest tokenDigest, Long userId, Instant expiresAt) {
    }
}
