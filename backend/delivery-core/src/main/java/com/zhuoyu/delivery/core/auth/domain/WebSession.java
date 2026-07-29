package com.zhuoyu.delivery.core.auth.domain;

import java.time.Instant;

public record WebSession(
    String sessionId,
    Long userId,
    Long accountAuthVersion,
    String refreshTokenHash,
    String status,
    Instant expiresAt
) {
    public static final String ACTIVE = "ACTIVE";
}
