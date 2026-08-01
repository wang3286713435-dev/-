package com.zhuoyu.delivery.core.rbac.application;

import java.time.Instant;

public record AuthorizationChangeTokenClaims(
    Long operatorId,
    Long targetUserId,
    String changeType,
    String requestDigest,
    long targetAuthVersion,
    Instant expiresAt
) {
}
