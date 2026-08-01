package com.zhuoyu.delivery.core.user.dto;

import java.time.Instant;

public record AuthorizationChangePreviewResponse(
    String changeToken,
    Instant expiresAt,
    long targetAuthVersion,
    AuthorizationChangeSummary summary
) {
}
