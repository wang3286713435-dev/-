package com.zhuoyu.delivery.core.auth.domain;

public record AuthenticatedPrincipal(
    Long userId,
    String username,
    Long currentProjectId,
    Long authVersion,
    String sessionId
) {
    public AuthenticatedPrincipal(
        Long userId,
        String username,
        Long currentProjectId,
        Long authVersion
    ) {
        this(userId, username, currentProjectId, authVersion, null);
    }

    public AuthenticatedPrincipal(Long userId, String username, Long currentProjectId) {
        this(userId, username, currentProjectId, 1L, null);
    }
}
